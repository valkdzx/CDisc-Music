package dev.valkdz.cdisc.util;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

final class ProxyCheck {

    private static final String TARGET = "www.youtube.com";
    private static final int TIMEOUT_MS = 10_000;
    private static final long QUIET_MS = 60_000;
    private static final AtomicLong lastFailureCheck = new AtomicLong();

    private ProxyCheck() {
    }

    static void afterFailure(String host, int port, String user, String password, Logger log, String what) {
        long now = System.currentTimeMillis();
        long before = lastFailureCheck.get();
        if (now - before < QUIET_MS || !lastFailureCheck.compareAndSet(before, now)) return;
        start(host, port, user, password, log, "after a failed request to " + what);
    }

    static void start(String host, int port, String user, String password, Logger log, String why) {
        Thread thread = new Thread(() -> run(host, port, user, password, log, why), "CDisc proxy check");
        thread.setDaemon(true);
        thread.start();
    }

    private static void run(String host, int port, String user, String password, Logger log, String why) {
        String proxy = host + ":" + port;
        log.info("Proxy check (" + why + "): connecting to " + proxy + (user != null ? " with a login" : " without a login")
                + ", Java " + System.getProperty("java.version") + ".");
        try {
            check(host, port, user, password, log, proxy);
        } catch (Exception e) {
            log.log(Level.WARNING, "Proxy check failed unexpectedly: " + describe(e), e);
        }
    }

    private static void check(String host, int port, String user, String password, Logger log, String proxy)
            throws IOException {
        InetAddress address;
        try {
            address = InetAddress.getByName(host);
        } catch (UnknownHostException e) {
            log.warning("Proxy check: the proxy host '" + host + "' does not resolve. Check proxy.address in sources.yml.");
            return;
        }
        String where = proxy + " (" + address.getHostAddress() + ")";

        long started = System.nanoTime();
        try (Socket socket = new Socket()) {
            try {
                socket.connect(new InetSocketAddress(address, port), TIMEOUT_MS);
            } catch (SocketTimeoutException e) {
                log.warning("Proxy check: no answer from " + where + " within 10 s. A firewall or the hosting "
                        + "provider is dropping traffic to it.");
                return;
            } catch (NoRouteToHostException e) {
                log.warning("Proxy check: no route to " + where + ": " + describe(e) + ".");
                return;
            } catch (ConnectException e) {
                log.warning("Proxy check: " + where + " refused the connection. Nothing listens on that port, "
                        + "or the proxy only lets in whitelisted IPs.");
                return;
            } catch (IOException e) {
                log.warning("Proxy check: could not connect to " + where + ": " + describe(e) + ".");
                return;
            }
            socket.setSoTimeout(TIMEOUT_MS);

            StringBuilder connect = new StringBuilder("CONNECT " + TARGET + ":443 HTTP/1.1\r\nHost: " + TARGET + ":443\r\n");
            if (user != null) {
                String token = Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
                connect.append("Proxy-Authorization: Basic ").append(token).append("\r\n");
            }
            OutputStream out = socket.getOutputStream();
            out.write(connect.append("\r\n").toString().getBytes(StandardCharsets.ISO_8859_1));
            out.flush();

            byte[] head;
            try {
                head = readHead(socket.getInputStream());
            } catch (SocketTimeoutException e) {
                log.warning("Proxy check: connected to " + where + ", but the proxy never answered CONNECT within 10 s.");
                return;
            } catch (EOFException e) {
                log.warning("Proxy check: " + where + " closed the connection without answering CONNECT. It may only "
                        + "accept whitelisted IPs, or it isn't an HTTP proxy.");
                return;
            } catch (IOException e) {
                log.warning("Proxy check: " + where + " broke the connection instead of answering CONNECT: "
                        + describe(e) + ".");
                return;
            }
            if (!isHttp(head)) {
                log.warning("Proxy check: " + where + notHttp(head));
                return;
            }

            List<String> lines = List.of(new String(head, StandardCharsets.ISO_8859_1).split("\r?\n"));
            String statusLine = lines.get(0).trim();
            int status = statusCode(statusLine);
            String by = header(lines, "Server");
            if (by == null) by = header(lines, "Via");
            String answeredBy = by == null ? "" : " Answered by: " + by + ".";

            if (status == 407) {
                List<String> offers = headers(lines, "Proxy-Authenticate");
                String offered = offers.isEmpty() ? "nothing" : String.join(", ", offers);
                boolean basic = offers.stream().anyMatch(o -> o.toLowerCase(Locale.ROOT).startsWith("basic"));
                if (user == null) {
                    log.warning("Proxy check: the proxy wants a login (HTTP 407, offers: " + offered
                            + "), but tokens.yml has none under proxy." + answeredBy);
                } else if (!basic && !offers.isEmpty()) {
                    log.warning("Proxy check: the proxy only offers " + offered
                            + " (HTTP 407); CDisc can log in with Basic only." + answeredBy);
                } else {
                    log.warning("Proxy check: the proxy rejected the login from tokens.yml (HTTP 407, offers: " + offered
                            + "). Check proxy.username and proxy.password." + answeredBy);
                }
                return;
            }
            if (status == 403) {
                log.warning("Proxy check: the proxy refused a tunnel to " + TARGET + ":443 (" + statusLine + "). It may "
                        + "block this host or port 443, or not allow this server's IP." + answeredBy);
                return;
            }
            if (status >= 500 && status < 600) {
                log.warning("Proxy check: the proxy could not reach " + TARGET + " itself (" + statusLine + ")."
                        + answeredBy);
                return;
            }
            if (status != 200) {
                log.warning("Proxy check: the proxy answered CONNECT with " + statusLine + "." + answeredBy);
                return;
            }

            SSLSocket tls;
            try {
                tls = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                        .createSocket(socket, TARGET, 443, false);
                tls.startHandshake();
            } catch (IOException e) {
                log.warning("Proxy check: the tunnel opened, but the TLS handshake with " + TARGET + " failed: "
                        + describe(e) + ". Something on the way is tampering with the traffic.");
                return;
            }
            String youtube;
            try {
                OutputStream secure = tls.getOutputStream();
                secure.write(("HEAD / HTTP/1.1\r\nHost: " + TARGET + "\r\nUser-Agent: CDisc proxy check\r\n"
                        + "Connection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                secure.flush();
                byte[] answer = readHead(tls.getInputStream());
                youtube = new String(answer, StandardCharsets.ISO_8859_1).split("\r?\n")[0].trim();
            } catch (IOException e) {
                log.warning("Proxy check: the tunnel and TLS work, but " + TARGET + " never answered: "
                        + describe(e) + ".");
                return;
            }
            long millis = (System.nanoTime() - started) / 1_000_000;
            log.info("Proxy check passed: " + proxy + " opened a tunnel to " + TARGET + " in " + millis
                    + " ms, and YouTube answered " + youtube + ".");
        }
    }

    private static byte[] readHead(InputStream in) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        while (head.size() < 16_384) {
            int b;
            try {
                b = in.read();
            } catch (SocketTimeoutException e) {
                if (head.size() == 0) throw e;
                break;
            }
            if (b < 0) {
                if (head.size() == 0) throw new EOFException();
                break;
            }
            head.write(b);
            String text = head.toString(StandardCharsets.ISO_8859_1);
            if (text.length() == 2 && text.charAt(0) < 0x20) break;
            if (!text.startsWith("HT") && text.length() >= 2 && (text.length() >= 80 || b == '\n')) break;
            if (text.endsWith("\r\n\r\n") || text.endsWith("\n\n")) break;
        }
        return head.toByteArray();
    }

    private static boolean isHttp(byte[] head) {
        return new String(head, StandardCharsets.ISO_8859_1).startsWith("HTTP/");
    }

    private static String notHttp(byte[] head) {
        int first = head[0] & 0xFF;
        if (first == 0x15 || first == 0x16) {
            return " answered in TLS. This port expects an HTTPS proxy; CDisc talks plain HTTP to the proxy.";
        }
        if (first == 0x05 || (first == 0x00 && head.length > 1 && (head[1] == 0x5A || head[1] == 0x5B))) {
            return " answered in SOCKS. Only HTTP proxies are supported; use its HTTP port.";
        }
        StringBuilder shown = new StringBuilder();
        for (byte b : head) shown.append(b >= 0x20 && b < 0x7F ? (char) b : '.');
        return " did not answer in HTTP: " + shown + ".";
    }

    private static int statusCode(String statusLine) {
        String[] parts = statusLine.split(" ");
        try {
            return parts.length > 1 ? Integer.parseInt(parts[1]) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String header(List<String> lines, String name) {
        List<String> found = headers(lines, name);
        return found.isEmpty() ? null : found.get(0);
    }

    private static List<String> headers(List<String> lines, String name) {
        List<String> found = new ArrayList<>();
        String prefix = name.toLowerCase(Locale.ROOT) + ":";
        for (String line : lines) {
            if (line.toLowerCase(Locale.ROOT).startsWith(prefix)) found.add(line.substring(prefix.length()).trim());
        }
        return found;
    }

    static String describe(Throwable e) {
        String message = e.getMessage();
        return e.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
    }
}
