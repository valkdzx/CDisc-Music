package dev.valkdz.cdisc.util;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.logging.Logger;

// java.net.http drops Basic proxy auth on HTTPS tunnels for the whole JVM once any plugin built a client before
// NetProxy.prepare(), so tunnels go through this loopback hop, which logs in to the proxy itself.
final class ProxyRelay {

    private static final int CONNECT_TIMEOUT_MS = 10_000;

    private static volatile ServerSocket server;
    private static volatile ExecutorService pool;
    private static volatile Supplier<String[]> upstream;

    private ProxyRelay() {
    }

    static synchronized Proxy start(Supplier<String[]> route, Logger log) {
        upstream = route;
        if (server == null) {
            try {
                ServerSocket listening = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
                ExecutorService threads = Executors.newCachedThreadPool(work -> {
                    Thread thread = new Thread(work, "CDisc proxy login");
                    thread.setDaemon(true);
                    return thread;
                });
                server = listening;
                pool = threads;
                threads.execute(() -> accept(listening, threads));
                log.info("HTTPS requests reach the proxy through a local hop on port " + listening.getLocalPort()
                        + " that sends the proxy login itself.");
            } catch (IOException e) {
                log.warning("Couldn't open the local hop that logs in to the proxy (" + e.getMessage()
                        + "); HTTPS requests may be refused with HTTP 407.");
                return null;
            }
        }
        return new Proxy(Proxy.Type.HTTP, new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()));
    }

    static synchronized void shutdown() {
        ServerSocket listening = server;
        server = null;
        if (listening != null) {
            try {
                listening.close();
            } catch (IOException ignored) {
            }
        }
        ExecutorService threads = pool;
        pool = null;
        if (threads != null) threads.shutdownNow();
    }

    private static void accept(ServerSocket listening, ExecutorService threads) {
        while (!listening.isClosed()) {
            try {
                Socket client = listening.accept();
                threads.execute(() -> serve(client, threads));
            } catch (IOException | RejectedExecutionException e) {
                if (listening.isClosed()) return;
            }
        }
    }

    private static void serve(Socket client, ExecutorService threads) {
        Socket far = null;
        try {
            client.setSoTimeout(CONNECT_TIMEOUT_MS);
            String head = IpFamily.readHead(client.getInputStream());
            OutputStream toClient = client.getOutputStream();
            String[] request = head == null ? new String[0] : head.split("\r\n", 2)[0].split(" ");
            String[] route = upstream.get();
            if (request.length < 2 || !"CONNECT".equalsIgnoreCase(request[0]) || route == null) {
                toClient.write("HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
                client.close();
                return;
            }

            far = new Socket();
            far.connect(new InetSocketAddress(route[0], Integer.parseInt(route[1])), CONNECT_TIMEOUT_MS);
            far.setTcpNoDelay(true);
            far.setSoTimeout(CONNECT_TIMEOUT_MS);
            String login = Base64.getEncoder().encodeToString((route[2] + ":" + route[3]).getBytes(StandardCharsets.UTF_8));
            OutputStream toFar = far.getOutputStream();
            toFar.write(("CONNECT " + request[1] + " HTTP/1.1\r\nHost: " + request[1] + "\r\n"
                    + "Proxy-Authorization: Basic " + login + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            toFar.flush();

            String answer = IpFamily.readHead(far.getInputStream());
            if (answer == null) {
                toClient.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                client.close();
                far.close();
                return;
            }
            String statusLine = answer.split("\r\n", 2)[0];
            String[] status = statusLine.split(" ");
            if (status.length < 2 || !status[1].equals("200")) {
                toClient.write((statusLine + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.ISO_8859_1));
                client.close();
                far.close();
                return;
            }
            toClient.write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            toClient.flush();
            client.setSoTimeout(0);
            far.setSoTimeout(0);

            Socket tunnel = far;
            AtomicInteger finished = new AtomicInteger();
            threads.execute(() -> IpFamily.pump(tunnel, client, finished));
            IpFamily.pump(client, tunnel, finished);
        } catch (Exception e) {
            IpFamily.closeQuietly(client);
            IpFamily.closeQuietly(far);
        }
    }
}
