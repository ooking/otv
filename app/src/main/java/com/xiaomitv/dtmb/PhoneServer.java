package com.xiaomitv.dtmb;

import android.content.res.AssetManager;
import org.json.JSONObject;

import javax.net.ssl.SSLServerSocket;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Only packaged assets and same-origin JSON commands. No filesystem access or URL forwarding. */
final class PhoneServer {
    private final SSLServerSocket server;
    private final AssetManager assets;
    private final PhoneSettings settings;
    private final String origin;
    private final Runnable touch, disconnect;
    private final java.util.Set<Socket> sockets = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.Semaphore uploading = new java.util.concurrent.Semaphore(1);
    private String ticket;
    private volatile String session;
    private final ThreadPoolExecutor clients = new ThreadPoolExecutor(3,3,10,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(5));

    PhoneServer(SSLServerSocket server, AssetManager assets, PhoneSettings settings, String origin,
                String ticket, Runnable touch, Runnable disconnect) {
        this.server = server;
        this.assets = assets;
        this.settings = settings;
        this.origin = origin;
        this.ticket = ticket;
        this.touch = touch;
        this.disconnect = disconnect;
    }

    void listen() throws IOException {
        while (!server.isClosed()) {
            Socket socket = server.accept();
            sockets.add(socket);
            try {
                clients.execute(() -> {
                    try (socket) {
                        if (socket.getInetAddress().isSiteLocalAddress() && !server.isClosed()) {
                            socket.setSoTimeout(5000);
                            handle(socket);
                        }
                    } catch (Exception ignored) { /* Never log a credential or request body. */ }
                    finally { sockets.remove(socket); }
                });
            } catch (java.util.concurrent.RejectedExecutionException busy) {
                sockets.remove(socket);
                socket.close();
            }
        }
    }

    void close() {
        session = null;
        try { server.close(); } catch (IOException ignored) {}
        clients.shutdownNow();
        for (Socket socket : sockets) {
            try { socket.close(); } catch (IOException ignored) {}
        }
        sockets.clear();
    }

    private synchronized String claim(String key) {
        if (ticket == null || !ticket.equals(key) || server.isClosed()) return null;
        ticket = null;
        session = PhonePairing.secret();
        return session;
    }

    private void handle(Socket socket) throws Exception {
        BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int tail = 0;
        while (tail != 0x0d0a0d0a) {
            int b = in.read();
            if (b < 0 || head.size() >= 12288) throw new IOException();
            head.write(b);
            tail = tail << 8 | b;
        }
        String[] lines = head.toString("US-ASCII").split("\r\n");
        Map<String,String> headers = new HashMap<>();
        for (int i=1; i<lines.length; i++) {
            int split = lines[i].indexOf(':');
            if (split < 1) throw new IOException();
            String key = lines[i].substring(0,split).trim().toLowerCase(Locale.ROOT);
            if (headers.put(key,lines[i].substring(split+1).trim()) != null) throw new IOException();
        }
        if (!origin.equals("https://" + headers.get("host")) || headers.containsKey("transfer-encoding"))
            throw new IOException();
        String file = switch (lines[0]) {
            case "GET / HTTP/1.1" -> "index.html";
            case "GET /phone.js HTTP/1.1" -> "phone.js";
            case "GET /phone.css HTTP/1.1" -> "phone.css";
            case "GET /center.js HTTP/1.1" -> "center.js";
            case "GET /probes.js HTTP/1.1" -> "probes.js";
            case "GET /center.css HTTP/1.1" -> "center.css";
            case "GET /aerial.css HTTP/1.1" -> "aerial.css";
            case "GET /aerial-license.txt HTTP/1.1" -> "aerial-license.txt";
            default -> null;
        };
        if (file != null) {
            String mime = file.endsWith(".html") ? "text/html" : file.endsWith(".css") ? "text/css"
                    : file.endsWith(".js") ? "text/javascript" : "text/plain";
            try (InputStream asset = assets.open("phone/" + file)) {
                send(socket,200,mime,IptvNetwork.bytes(asset,256 * 1024));
            }
            return;
        }
        String key = headers.get("x-otv");
        if (!origin.equals(headers.get("origin")) || key == null) {
            json(socket,403,new JSONObject()); return;
        }
        boolean upload = "POST /upload HTTP/1.1".equals(lines[0]);
        int length = Integer.parseInt(headers.getOrDefault("content-length","0"));
        JSONObject command;
        if (upload) {
            if (!key.equals(session) || !"application/octet-stream".equals(headers.get("content-type"))) {
                json(socket,403,new JSONObject()); return;
            }
            String kind = headers.get("x-otv-file");
            int limit = "xml".equals(kind) ? 8*1024*1024 : 2*1024*1024;
            if (length<=0 || length>limit || !uploading.tryAcquire()) {
                json(socket,400,new JSONObject()); return;
            }
            try {
                byte[] data = new byte[length];
                new DataInputStream(in).readFully(data);
                command = switch (kind) {
                    case "xml" -> new JSONObject().put("action","xmlUpload").put("bytes",data)
                            .put("shift",Integer.parseInt(headers.getOrDefault("x-otv-shift","0")));
                    case "logo" -> new JSONObject().put("action","logo").put("bytes",data)
                            .put("id",headers.get("x-otv-id"));
                    case "restore" -> new JSONObject().put("action","restore")
                            .put("backup",new JSONObject(new String(data,StandardCharsets.UTF_8)));
                    default -> throw new IOException();
                };
            } finally { uploading.release(); }
        } else {
            if (!"POST /api HTTP/1.1".equals(lines[0]) || !"application/json".equals(headers.get("content-type"))
                    || length < 2 || length > 32768) {
                json(socket,400,new JSONObject()); return;
            }
            byte[] data = new byte[length];
            new DataInputStream(in).readFully(data);
            command = new JSONObject(new String(data,StandardCharsets.UTF_8));
            if (command.has("bytes")) { json(socket,400,new JSONObject()); return; }
        }
        String action = command.getString("action");
        if ("pair".equals(action)) {
            String auth = claim(key);
            if (auth == null) { json(socket,403,new JSONObject()); return; }
            touch.run();
            json(socket,200,new JSONObject().put("session",auth));
            return;
        }
        if (key == null || !key.equals(session)) { json(socket,403,new JSONObject()); return; }
        if ("disconnect".equals(action)) {
            json(socket,200,new JSONObject());
            disconnect.run();
            return;
        }
        // An idle browser left on the home tab must not keep a pairing alive.
        if (!command.optBoolean("passive") || !("live".equals(action) || "state".equals(action))) touch.run();
        try {
            JSONObject result = settings.execute(command).get(100, TimeUnit.SECONDS);
            json(socket,200,result);
            settings.replied(command);
        } catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException failed) {
            json(socket,400,new JSONObject().put("error","failed"));
        }
    }

    private void json(Socket socket,int status,JSONObject data) throws IOException {
        send(socket,status,"application/json",data.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void send(Socket socket,int status,String mime,byte[] data) throws IOException {
        String header = "HTTP/1.1 " + status + (status == 200 ? " OK" : " Error")
                + "\r\nContent-Type: " + mime + "; charset=utf-8\r\nContent-Length: " + data.length
                + "\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n"
                + "X-Content-Type-Options: nosniff\r\nContent-Security-Policy: default-src 'none'; "
                + "script-src 'self'; style-src 'self'; connect-src 'self'; frame-ancestors 'none'; "
                + "base-uri 'none'; form-action 'none'\r\n\r\n";
        socket.getOutputStream().write(header.getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().write(data);
        socket.getOutputStream().flush();
    }
}
