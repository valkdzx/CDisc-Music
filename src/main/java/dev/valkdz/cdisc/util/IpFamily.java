package dev.valkdz.cdisc.util;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Logger;

// The JDK fixes its IPv4/IPv6 order at startup and java.net.http cannot bind a local address on
// Java 16, so HTTPS is tunnelled through a loopback CONNECT proxy that picks the family itself.
public final class IpFamily {

    public enum Mode { ANY, IPV4, IPV6, AUTO }

    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int HEAD_LIMIT = 8192;

    private static volatile Mode mode = Mode.ANY;
    private static volatile boolean upstreamProxy;
    private static volatile boolean ipv6;
    // One port per version: HttpClient pools connections by proxy, so a switch must change the proxy.
    private static volatile ServerSocket v4Server;
    private static volatile ServerSocket v6Server;
    private static volatile ExecutorService pool;

    private IpFamily() {
    }

    public static Mode parse(String setting) {
        if (setting == null) return Mode.ANY;
        return switch (setting.trim().toLowerCase(Locale.ROOT)) {
            case "ipv4", "4" -> Mode.IPV4;
            case "ipv6", "6" -> Mode.IPV6;
            case "auto" -> Mode.AUTO;
            default -> Mode.ANY;
        };
    }

    public static synchronized void configure(String setting, boolean throughProxy, Logger log) {
        Mode wanted = parse(setting);
        Mode before = mode;
        upstreamProxy = throughProxy;

        if (wanted == Mode.ANY) {
            mode = Mode.ANY;
            if (before != Mode.ANY) log.info("Requests go out over whichever IP version the system picks again.");
            return;
        }
        if (throughProxy) {
            log.warning("proxy.ip-version is ignored while proxy.address is set: the proxy picks the IP version.");
        }
        if (!start(log)) {
            mode = Mode.ANY;
            return;
        }

        if (wanted != before) ipv6 = wanted == Mode.IPV6;
        mode = wanted;
        if (wanted != before) {
            log.info("HTTPS requests go out over " + current()
                    + (wanted == Mode.AUTO ? ", switching IP version when YouTube keeps refusing this one." : "."));
        }
    }

    public static String current() {
        return mode == Mode.ANY ? null : ipv6 ? "IPv6" : "IPv4";
    }

    public static boolean flip(Logger log) {
        if (mode != Mode.AUTO || upstreamProxy) return false;
        ipv6 = !ipv6;
        log.info("YouTube kept refusing requests from this address; switching to " + current() + ".");
        return true;
    }

    public static Proxy proxyFor(URI uri) {
        ServerSocket listening = ipv6 ? v6Server : v4Server;
        if (mode == Mode.ANY || listening == null || uri == null) return null;
        if (!"https".equalsIgnoreCase(uri.getScheme())) return null;
        return new Proxy(Proxy.Type.HTTP,
                new InetSocketAddress(InetAddress.getLoopbackAddress(), listening.getLocalPort()));
    }

    public static synchronized void shutdown() {
        mode = Mode.ANY;
        for (ServerSocket listening : new ServerSocket[]{v4Server, v6Server}) {
            if (listening == null) continue;
            try {
                listening.close();
            } catch (IOException ignored) {
            }
        }
        v4Server = null;
        v6Server = null;
        ExecutorService threads = pool;
        pool = null;
        if (threads != null) threads.shutdownNow();
    }

    private static boolean start(Logger log) {
        if (v4Server != null) return true;
        try {
            ServerSocket v4 = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            ServerSocket v6;
            try {
                v6 = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            } catch (IOException e) {
                v4.close();
                throw e;
            }
            ExecutorService threads = Executors.newCachedThreadPool(work -> {
                Thread thread = new Thread(work, "CDisc IP route");
                thread.setDaemon(true);
                return thread;
            });
            v4Server = v4;
            v6Server = v6;
            pool = threads;
            threads.execute(() -> accept(v4, false, threads));
            threads.execute(() -> accept(v6, true, threads));
            return true;
        } catch (IOException e) {
            log.warning("Couldn't open the local route that picks the IP version (" + e.getMessage()
                    + "); requests go out over whichever version the system picks.");
            return false;
        }
    }

    private static void accept(ServerSocket listening, boolean wantV6, ExecutorService threads) {
        while (!listening.isClosed()) {
            try {
                Socket client = listening.accept();
                threads.execute(() -> serve(client, wantV6, threads));
            } catch (IOException | java.util.concurrent.RejectedExecutionException e) {
                if (listening.isClosed()) return;
            }
        }
    }

    private static void serve(Socket client, boolean wantV6, ExecutorService threads) {
        Socket upstream = null;
        try {
            client.setSoTimeout(CONNECT_TIMEOUT_MS);
            String head = readHead(client.getInputStream());
            OutputStream toClient = client.getOutputStream();

            String[] request = head == null ? new String[0] : head.split("\r\n", 2)[0].split(" ");
            if (request.length < 2 || !"CONNECT".equalsIgnoreCase(request[0])) {
                toClient.write("HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
                client.close();
                return;
            }

            upstream = connect(request[1], wantV6);
            if (upstream == null) {
                toClient.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
                client.close();
                return;
            }
            toClient.write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            toClient.flush();
            client.setSoTimeout(0);

            Socket far = upstream;
            java.util.concurrent.atomic.AtomicInteger finished = new java.util.concurrent.atomic.AtomicInteger();
            threads.execute(() -> pump(far, client, finished));
            pump(client, far, finished);
        } catch (Exception e) {
            closeQuietly(client);
            closeQuietly(upstream);
        }
    }

    private static Socket connect(String target, boolean wantV6) {
        int colon = target.lastIndexOf(':');
        if (colon <= 0) return null;
        String host = target.substring(0, colon);
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        int port;
        try {
            port = Integer.parseInt(target.substring(colon + 1));
        } catch (NumberFormatException e) {
            return null;
        }

        InetAddress[] all;
        try {
            all = InetAddress.getAllByName(host);
        } catch (IOException e) {
            return null;
        }

        // A host with no address of the chosen version is still reached over the other one.
        List<InetAddress> order = new ArrayList<>();
        for (InetAddress address : all) if ((address instanceof Inet6Address) == wantV6) order.add(address);
        for (InetAddress address : all) if ((address instanceof Inet6Address) != wantV6) order.add(address);

        for (InetAddress address : order) {
            Socket socket = new Socket();
            try {
                socket.connect(new InetSocketAddress(address, port), CONNECT_TIMEOUT_MS);
                socket.setTcpNoDelay(true);
                return socket;
            } catch (IOException e) {
                closeQuietly(socket);
            }
        }
        return null;
    }

    private static String readHead(InputStream in) throws IOException {
        byte[] head = new byte[HEAD_LIMIT];
        int length = 0;
        while (length < HEAD_LIMIT) {
            int next = in.read();
            if (next < 0) return null;
            head[length++] = (byte) next;
            if (length >= 4 && head[length - 4] == '\r' && head[length - 3] == '\n'
                    && head[length - 2] == '\r' && head[length - 1] == '\n') {
                return new String(head, 0, length, StandardCharsets.US_ASCII);
            }
        }
        return null;
    }

    private static void pump(Socket from, Socket to, java.util.concurrent.atomic.AtomicInteger finished) {
        byte[] buffer = new byte[16 * 1024];
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            int read;
            while ((read = in.read(buffer)) >= 0) {
                out.write(buffer, 0, read);
                out.flush();
            }
            to.shutdownOutput();
        } catch (IOException e) {
            closeQuietly(from);
            closeQuietly(to);
            return;
        }
        if (finished.incrementAndGet() == 2) {
            closeQuietly(from);
            closeQuietly(to);
        }
    }

    private static void closeQuietly(Socket socket) {
        if (socket == null) return;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
