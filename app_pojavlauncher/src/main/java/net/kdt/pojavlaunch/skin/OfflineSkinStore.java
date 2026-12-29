package net.kdt.pojavlaunch.skin;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import net.kdt.pojavlaunch.value.MinecraftAccount;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.regex.Pattern;

public final class OfflineSkinStore {
    private static final int MAX_SKIN_BYTES = 8 * 1024 * 1024;
    private static final int MAX_SKIN_DIMENSION = 1024;
    private static final Pattern USERNAME_PATTERN = Pattern.compile("[A-Za-z0-9_]{3,16}");
    private static final byte[] PNG_SIGNATURE = new byte[]{
            (byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a
    };

    private OfflineSkinStore() {}

    public static boolean hasSkin(Context context, MinecraftAccount account) {
        return account != null && account.username != null && account.isLocal() && account.hasOfflineSkin
                && getSkinFile(context, account).isFile();
    }

    public static File getSkinFile(Context context, MinecraftAccount account) {
        if (account == null || account.username == null
                || !USERNAME_PATTERN.matcher(account.username).matches()) {
            throw new IllegalArgumentException("Invalid offline account name.");
        }
        return new File(new File(context.getFilesDir(), "offline-skins"), account.username + ".png");
    }

    public static void importSkin(Context context, MinecraftAccount account, Uri uri) throws IOException {
        if (account == null || !account.isLocal()) {
            throw new IOException("Select an Offline account before applying a skin.");
        }

        byte[] source;
        try (InputStream input = context.getContentResolver().openInputStream(uri);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (input == null) throw new IOException("Could not open the selected PNG skin.");
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (output.size() + count > MAX_SKIN_BYTES) {
                    throw new IOException("Skin PNGs must be 8 MB or smaller.");
                }
                output.write(buffer, 0, count);
            }
            source = output.toByteArray();
        }

        if (!hasPngSignature(source)) throw new IOException("Select a valid PNG skin file.");
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(source, 0, source.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0
                || bounds.outWidth > MAX_SKIN_DIMENSION || bounds.outHeight > MAX_SKIN_DIMENSION
                || !isSupportedSize(bounds.outWidth, bounds.outHeight)) {
            throw new IOException("Skin dimensions must be a multiple of 64x64 or 64x32, up to 1024 pixels.");
        }

        Bitmap bitmap = BitmapFactory.decodeByteArray(source, 0, source.length);
        if (bitmap == null) throw new IOException("The selected PNG skin could not be decoded.");

        File directory = new File(context.getFilesDir(), "offline-skins");
        if (!directory.isDirectory() && !directory.mkdirs()) {
            bitmap.recycle();
            throw new IOException("Could not create the Offline skins folder.");
        }
        File target = getSkinFile(context, account);
        File temporary = new File(directory, account.username + ".png.part");
        try (FileOutputStream output = new FileOutputStream(temporary)) {
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                throw new IOException("Could not encode the selected PNG skin.");
            }
            output.getFD().sync();
        } finally {
            bitmap.recycle();
        }

        if (target.exists() && !target.delete()) {
            temporary.delete();
            throw new IOException("Could not replace the previous Offline skin.");
        }
        if (!temporary.renameTo(target)) {
            temporary.delete();
            throw new IOException("Could not save the selected Offline skin.");
        }
        account.hasOfflineSkin = true;
        account.save();
    }

    public static void removeSkin(Context context, MinecraftAccount account) throws IOException {
        if (account == null || !account.isLocal()) {
            throw new IOException("Select an Offline account before removing a skin.");
        }
        account.hasOfflineSkin = false;
        account.save();
        File skinFile = getSkinFile(context, account);
        if (skinFile.exists() && !skinFile.delete()) {
            throw new IOException("Could not remove the saved Offline skin file.");
        }
    }

    private static boolean hasPngSignature(byte[] bytes) {
        if (bytes.length < PNG_SIGNATURE.length) return false;
        for (int i = 0; i < PNG_SIGNATURE.length; i++) {
            if (bytes[i] != PNG_SIGNATURE[i]) return false;
        }
        return true;
    }

    private static boolean isSupportedSize(int width, int height) {
        return width % 64 == 0 && height % 32 == 0
                && (width == height || width == height * 2);
    }
}
