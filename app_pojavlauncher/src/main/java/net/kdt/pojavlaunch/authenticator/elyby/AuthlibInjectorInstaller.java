package net.kdt.pojavlaunch.authenticator.elyby;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public final class AuthlibInjectorInstaller {
    private static final String TAG = "AuthlibInjector";
    private static final String DOWNLOAD_URL =
            "https://github.com/yushijinhun/authlib-injector/releases/download/v1.2.8/authlib-injector-1.2.8.jar";
    private static final String EXPECTED_SHA256 =
            "9c7f4343e6c82034958ffb48c14a2cb0c85928be7283103ce17da00c6d5a7b10";
    private static final long EXPECTED_SIZE = 349681L;
    private static final int MAX_ATTEMPTS = 3;

    private AuthlibInjectorInstaller() {}

    public static synchronized File ensureInstalled(Context context) throws IOException {
        File directory = new File(context.getFilesDir(), "authlib-injector");
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Unable to create the Authlib Injector directory.");
        }

        File target = new File(directory, "authlib-injector-1.2.8.jar");
        if (isVerified(target)) return target;
        if (target.exists() && !target.delete()) {
            throw new IOException("Unable to remove the invalid Authlib Injector cache.");
        }

        IOException lastFailure = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                downloadVerified(directory, target);
                return target;
            } catch (IOException e) {
                lastFailure = e;
                Log.w(TAG, "Authlib Injector download attempt " + attempt + " failed.", e);
            }
        }
        throw new IOException("Could not install the verified Authlib Injector after "
                + MAX_ATTEMPTS + " attempts.", lastFailure);
    }

    private static void downloadVerified(File directory, File target) throws IOException {
        File temporary = new File(directory, target.getName() + ".part");
        if (temporary.exists() && !temporary.delete()) {
            throw new IOException("Unable to clear the temporary Authlib Injector download.");
        }

        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(DOWNLOAD_URL).openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", "JG Launcher v3.1");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("Authlib Injector download returned HTTP "
                        + connection.getResponseCode() + ".");
            }

            MessageDigest digest = sha256();
            long totalBytes = 0;
            byte[] buffer = new byte[16384];
            try (InputStream input = connection.getInputStream();
                 FileOutputStream output = new FileOutputStream(temporary)) {
                int count;
                while ((count = input.read(buffer)) != -1) {
                    totalBytes += count;
                    if (totalBytes > EXPECTED_SIZE) {
                        throw new IOException("Authlib Injector download exceeds the expected size.");
                    }
                    digest.update(buffer, 0, count);
                    output.write(buffer, 0, count);
                }
                output.getFD().sync();
            }

            if (totalBytes != EXPECTED_SIZE || !EXPECTED_SHA256.equals(toHex(digest.digest()))) {
                throw new IOException("Authlib Injector download failed SHA-256 verification.");
            }
            if (!temporary.renameTo(target)) {
                throw new IOException("Unable to activate the verified Authlib Injector download.");
            }
        } finally {
            if (connection != null) connection.disconnect();
            if (temporary.exists() && !temporary.delete()) {
                Log.w(TAG, "Could not remove the temporary Authlib Injector download.");
            }
        }
    }

    private static boolean isVerified(File file) throws IOException {
        if (!file.isFile() || file.length() != EXPECTED_SIZE) return false;
        MessageDigest digest = sha256();
        byte[] buffer = new byte[16384];
        try (FileInputStream input = new FileInputStream(file)) {
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        return EXPECTED_SHA256.equals(toHex(digest.digest()));
    }

    private static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 is unavailable on this device.", e);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format("%02x", value & 0xff));
        return result.toString();
    }
}
