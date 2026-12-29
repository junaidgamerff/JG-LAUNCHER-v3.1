package net.kdt.pojavlaunch.authenticator.elyby;

import static net.kdt.pojavlaunch.PojavApplication.sExecutorService;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import androidx.annotation.Nullable;

import net.kdt.pojavlaunch.Tools;
import net.kdt.pojavlaunch.authenticator.listener.DoneListener;
import net.kdt.pojavlaunch.authenticator.listener.ErrorListener;
import net.kdt.pojavlaunch.authenticator.listener.ProgressListener;
import net.kdt.pojavlaunch.value.MinecraftAccount;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Pattern;

public final class ElyByLogin {
    private static final String AUTH_SERVER = "https://authserver.ely.by";
    private static final int MAX_RESPONSE_SIZE = 1_048_576;
    private static final Pattern UUID_PATTERN = Pattern.compile("^[0-9a-fA-F]{32}$");

    private ElyByLogin() {}

    public static void authenticate(Context context, String login, String password, String totp,
                                    @Nullable ProgressListener progressListener,
                                    @Nullable DoneListener doneListener, @Nullable ErrorListener errorListener) {
        Context appContext = context.getApplicationContext();
        sExecutorService.execute(() -> {
            try {
                if (progressListener != null) Tools.runOnUiThread(() -> progressListener.onLoginProgress(1));
                MinecraftAccount account = authenticate(login, password, totp);
                if (progressListener != null) Tools.runOnUiThread(() -> progressListener.onLoginProgress(4));
                AuthlibInjectorInstaller.ensureInstalled(appContext);
                account.save();
                if (progressListener != null) Tools.runOnUiThread(() -> progressListener.onLoginProgress(5));
                postDone(doneListener, account);
            } catch (Exception e) {
                Log.e("ElyByLogin", "Ely.by authentication failed.", e);
                postError(errorListener, e);
            }
        });
    }

    public static void refresh(MinecraftAccount account, @Nullable ProgressListener progressListener,
                               @Nullable DoneListener doneListener,
                               @Nullable ErrorListener errorListener) {
        sExecutorService.execute(() -> {
            try {
                if (progressListener != null) Tools.runOnUiThread(() -> progressListener.onLoginProgress(1));
                MinecraftAccount refreshed = refresh(account);
                refreshed.save();
                if (progressListener != null) Tools.runOnUiThread(() -> progressListener.onLoginProgress(5));
                postDone(doneListener, refreshed);
            } catch (Exception e) {
                Log.e("ElyByLogin", "Ely.by token refresh failed.", e);
                postError(errorListener, e);
            }
        });
    }

    private static MinecraftAccount authenticate(String login, String password, String totp)
            throws IOException, JSONException {
        if (login == null || login.trim().isEmpty() || login.length() > 320
                || password == null || password.isEmpty() || password.length() > 1024) {
            throw new IOException("Enter your Ely.by username/email and password.");
        }
        if (totp != null && !totp.isEmpty() && !totp.matches("[0-9]{6,8}")) {
            throw new IOException("The Ely.by authenticator code must contain 6-8 digits.");
        }

        String clientToken = UUID.randomUUID().toString();
        JSONObject request = new JSONObject();
        request.put("username", login.trim());
        request.put("password", password + (totp == null || totp.isEmpty() ? "" : ":" + totp));
        request.put("clientToken", clientToken);
        request.put("requestUser", true);
        JSONObject agent = new JSONObject();
        agent.put("name", "Minecraft");
        agent.put("version", 1);
        request.put("agent", agent);

        return accountFromResponse(post("/auth/authenticate", request), clientToken);
    }

    private static MinecraftAccount refresh(MinecraftAccount account) throws IOException, JSONException {
        if (account == null || !account.isElyBy || account.clientToken == null
                || account.accessToken == null || account.accessToken.equals("0")) {
            throw new IOException("A saved Ely.by account is required to refresh.");
        }
        JSONObject request = new JSONObject();
        request.put("accessToken", account.accessToken);
        request.put("clientToken", account.clientToken);
        request.put("requestUser", true);
        return accountFromResponse(post("/auth/refresh", request), account.clientToken);
    }

    private static JSONObject post(String endpoint, JSONObject payload) throws IOException, JSONException {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(AUTH_SERVER + endpoint).openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(25000);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setDoOutput(true);

            byte[] requestBody = payload.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(requestBody);
            }

            int status = connection.getResponseCode();
            InputStream responseStream = status >= 200 && status < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            String body = responseStream == null ? "" : readLimited(responseStream);
            if (body.length() > MAX_RESPONSE_SIZE) {
                throw new IOException("Ely.by returned an unexpectedly large response.");
            }
            if (status != HttpURLConnection.HTTP_OK) {
                if (status == HttpURLConnection.HTTP_UNAUTHORIZED || status == HttpURLConnection.HTTP_FORBIDDEN) {
                    throw new IOException("Ely.by rejected the credentials or authenticator code.");
                }
                throw new IOException("Ely.by authentication failed with HTTP " + status + ".");
            }
            try {
                return new JSONObject(body);
            } catch (JSONException e) {
                throw new IOException("Ely.by returned an invalid authentication response.", e);
            }
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String readLimited(InputStream input) throws IOException {
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            int total = 0;
            while ((count = stream.read(buffer)) != -1) {
                total += count;
                if (total > MAX_RESPONSE_SIZE) {
                    throw new IOException("Ely.by returned an unexpectedly large response.");
                }
                output.write(buffer, 0, count);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static MinecraftAccount accountFromResponse(JSONObject response, String expectedClientToken)
            throws IOException, JSONException {
        String accessToken = requiredString(response, "accessToken");
        String clientToken = requiredString(response, "clientToken");
        if (!expectedClientToken.equals(clientToken)) {
            throw new IOException("Ely.by returned an unexpected client token.");
        }
        JSONObject profile = response.optJSONObject("selectedProfile");
        if (profile == null) {
            throw new IOException("Ely.by did not return a selected Minecraft profile.");
        }
        String profileId = requiredString(profile, "id");
        if (UUID_PATTERN.matcher(profileId).matches()) {
            profileId = profileId.substring(0, 8) + "-" + profileId.substring(8, 12) + "-"
                    + profileId.substring(12, 16) + "-" + profileId.substring(16, 20) + "-"
                    + profileId.substring(20);
        }

        MinecraftAccount account = new MinecraftAccount();
        account.accessToken = accessToken;
        account.clientToken = clientToken;
        account.username = requiredString(profile, "name");
        account.profileId = profileId;
        account.expiresAt = readTokenExpiry(accessToken);
        account.isElyBy = true;
        return account;
    }

    private static String requiredString(JSONObject object, String key) throws IOException {
        String value = object.optString(key, null);
        if (value == null || value.trim().isEmpty() || value.equals("null")) {
            throw new IOException("Ely.by response is missing " + key + ".");
        }
        return value;
    }

    private static long readTokenExpiry(String accessToken) {
        String[] parts = accessToken.split("\\.");
        if (parts.length != 3) return 0L;
        try {
            byte[] payload = Base64.decode(parts[1], Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
            JSONObject claims = new JSONObject(new String(payload, StandardCharsets.UTF_8));
            long expirySeconds = claims.optLong("exp", 0L);
            return expirySeconds > 0L && expirySeconds <= Long.MAX_VALUE / 1000L
                    ? expirySeconds * 1000L : 0L;
        } catch (JSONException | IllegalArgumentException ignored) {
            return 0L;
        }
    }

    private static void postDone(@Nullable DoneListener listener, MinecraftAccount account) {
        if (listener != null) Tools.runOnUiThread(() -> listener.onLoginDone(account));
    }

    private static void postError(@Nullable ErrorListener listener, Exception error) {
        if (listener != null) Tools.runOnUiThread(() -> listener.onLoginError(error));
    }
}
