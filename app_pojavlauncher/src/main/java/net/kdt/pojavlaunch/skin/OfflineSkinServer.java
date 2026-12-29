package net.kdt.pojavlaunch.skin;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import net.kdt.pojavlaunch.value.MinecraftAccount;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class OfflineSkinServer implements AutoCloseable {
    private static final String TAG = "OfflineSkinServer";
    private final ServerSocket serverSocket;
    private final ExecutorService clientExecutor = Executors.newCachedThreadPool();
    private final KeyPair signingKey;
    private final byte[] skinBytes;
    private final String skinHash;
    private final String profileName;
    private final boolean offlineSkinSlim;
    private final String rootUrl;
    private volatile boolean running = true;

    private OfflineSkinServer(Context context, MinecraftAccount account) throws Exception {
        File skinFile = OfflineSkinStore.getSkinFile(context, account);
        if (!OfflineSkinStore.hasSkin(context, account) || !skinFile.isFile()) {
            throw new IOException("The selected Offline account has no saved skin.");
        }
        skinBytes = readSkin(skinFile);
        skinHash = toHex(MessageDigest.getInstance("SHA-256").digest(skinBytes));
        profileName = account.username;
        offlineSkinSlim = account.offlineSkinSlim;
        KeyPairGenerator keyPairGenerator = KeyPairGenerator.getInstance("RSA");
        keyPairGenerator.initialize(2048);
        signingKey = keyPairGenerator.generateKeyPair();
        serverSocket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        rootUrl = "http://127.0.0.1:" + serverSocket.getLocalPort() + "/";
        Thread serverThread = new Thread(this::acceptConnections, "JG-Offline-Skin-Server");
        serverThread.setDaemon(true);
        serverThread.start();
    }

    public static OfflineSkinServer start(Context context, MinecraftAccount account) throws IOException {
        try {
            return new OfflineSkinServer(context.getApplicationContext(), account);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Could not start the Offline skin server.", e);
        }
    }

    public String getApiRoot() {
        return rootUrl;
    }

    @Override
    public void close() {
        running = false;
        try {
            serverSocket.close();
        } catch (IOException e) {
            Log.w(TAG, "Could not close the Offline skin server socket.", e);
        }
        clientExecutor.shutdownNow();
    }

    private void acceptConnections() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                clientExecutor.execute(() -> serve(socket));
            } catch (IOException e) {
                if (running) Log.e(TAG, "Offline skin server stopped unexpectedly.", e);
                return;
            }
        }
    }

    private void serve(Socket socket) {
        try (Socket client = socket) {
            client.setSoTimeout(3000);
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
            String requestLine = reader.readLine();
            if (requestLine == null || requestLine.length() > 4096) {
                respond(client, 400, "Bad Request", "text/plain", new byte[0]);
                return;
            }
            String[] request = requestLine.split(" ", 3);
            if (request.length != 3 || !request[0].equals("GET")) {
                respond(client, 405, "Method Not Allowed", "text/plain", new byte[0]);
                return;
            }
            String header;
            int headerBytes = 0;
            while ((header = reader.readLine()) != null && !header.isEmpty()) {
                headerBytes += header.length();
                if (headerBytes > 16384) {
                    respond(client, 431, "Request Header Fields Too Large", "text/plain", new byte[0]);
                    return;
                }
            }

            String path = request[1];
            int queryIndex = path.indexOf('?');
            String query = queryIndex < 0 ? "" : path.substring(queryIndex + 1);
            if (queryIndex >= 0) path = path.substring(0, queryIndex);
            if (path.equals("/")) {
                respond(client, 200, "OK", "application/json; charset=utf-8", createMetadata());
            } else if (path.startsWith("/sessionserver/session/minecraft/profile/")) {
                String profileId = path.substring("/sessionserver/session/minecraft/profile/".length());
                if (!profileId.matches("[0-9a-fA-F-]{32,36}")) {
                    respond(client, 204, "No Content", "application/json", new byte[0]);
                } else {
                    respond(client, 200, "OK", "application/json; charset=utf-8",
                            createProfile(profileId.replace("-", ""), query.contains("unsigned=false")));
                }
            } else if (path.equals("/textures/" + skinHash + ".png")) {
                respond(client, 200, "OK", "image/png", skinBytes);
            } else {
                respond(client, 404, "Not Found", "text/plain", new byte[0]);
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not serve an Offline skin request.", e);
        }
    }

    private byte[] createMetadata() throws Exception {
        JSONObject metadata = new JSONObject();
        JSONObject server = new JSONObject();
        server.put("serverName", "JG Launcher Offline Skins");
        server.put("implementationName", "JG Launcher");
        server.put("implementationVersion", "3.1");
        server.put("feature.no_mojang_namespace", true);
        metadata.put("meta", server);

        JSONObject routes = new JSONObject();
        routes.put("sessionserver.mojang.com",
                "http://127.0.0.1:" + serverSocket.getLocalPort() + "/sessionserver");
        metadata.put("serverRoutes", routes);
        metadata.put("skinDomains", new JSONArray().put("127.0.0.1"));
        metadata.put("signaturePublickey", toPem(signingKey.getPublic().getEncoded()));
        return metadata.toString().getBytes(StandardCharsets.UTF_8);
    }

    private byte[] createProfile(String profileId, boolean signed) throws Exception {
        JSONObject skin = new JSONObject();
        skin.put("url", rootUrl + "textures/" + skinHash + ".png");
        if (accountUsesSlimModel()) {
            skin.put("metadata", new JSONObject().put("model", "slim"));
        }
        JSONObject textures = new JSONObject();
        textures.put("timestamp", System.currentTimeMillis());
        textures.put("profileId", profileId);
        textures.put("profileName", profileName);
        textures.put("textures", new JSONObject().put("SKIN", skin));
        String encodedTextures = Base64.encodeToString(
                textures.toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);

        JSONObject textureProperty = new JSONObject();
        textureProperty.put("name", "textures");
        textureProperty.put("value", encodedTextures);
        if (signed) {
            Signature signature = Signature.getInstance("SHA1withRSA");
            signature.initSign(signingKey.getPrivate());
            signature.update(encodedTextures.getBytes(StandardCharsets.UTF_8));
            textureProperty.put("signature",
                    Base64.encodeToString(signature.sign(), Base64.NO_WRAP));
        }

        JSONArray properties = new JSONArray().put(textureProperty);
        JSONObject profile = new JSONObject();
        profile.put("id", profileId);
        profile.put("name", profileName);
        profile.put("properties", properties);
        return profile.toString().getBytes(StandardCharsets.UTF_8);
    }

    private boolean accountUsesSlimModel() {
        return offlineSkinSlim;
    }

    private static byte[] readSkin(File skinFile) throws IOException {
        try (FileInputStream input = new FileInputStream(skinFile);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (output.size() + count > 8 * 1024 * 1024) {
                    throw new IOException("The saved Offline skin is too large.");
                }
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private static String toPem(byte[] bytes) {
        String encoded = Base64.encodeToString(bytes, Base64.NO_WRAP);
        StringBuilder pem = new StringBuilder("-----BEGIN PUBLIC KEY-----\n");
        for (int i = 0; i < encoded.length(); i += 64) {
            pem.append(encoded, i, Math.min(i + 64, encoded.length())).append('\n');
        }
        return pem.append("-----END PUBLIC KEY-----").toString();
    }

    private static String toHex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format("%02x", value & 0xff));
        return result.toString();
    }

    private static void respond(Socket socket, int code, String message,
                                String contentType, byte[] body) throws IOException {
        OutputStream output = socket.getOutputStream();
        String headers = "HTTP/1.1 " + code + " " + message + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n"
                + "Cache-Control: no-store\r\n\r\n";
        output.write(headers.getBytes(StandardCharsets.US_ASCII));
        output.write(body);
        output.flush();
    }
}
