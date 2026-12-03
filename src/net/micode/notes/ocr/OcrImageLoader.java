package net.micode.notes.ocr;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;

import androidx.exifinterface.media.ExifInterface;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Copies only the selected image to private cache and decodes a bounded, upright bitmap. */
public final class OcrImageLoader {
    public static final int MAX_EDGE = 2560;
    public static final long MAX_PIXELS = 4L * 1024 * 1024;
    public static final long MAX_FILE_BYTES = 32L * 1024 * 1024;

    public static final class Image {
        public final File file;
        public final Bitmap bitmap;
        Image(File file, Bitmap bitmap) { this.file = file; this.bitmap = bitmap; }
    }

    private OcrImageLoader() { }

    public static Image importImage(Context context, Uri uri) throws IOException {
        if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            throw new IOException("Unsupported image source");
        }
        File directory = new File(context.getCacheDir(), "ocr_images");
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Image cache unavailable");
        }
        File file = File.createTempFile("ocr-", ".img", directory);
        try {
            try (InputStream input = context.getContentResolver().openInputStream(uri);
                 FileOutputStream output = new FileOutputStream(file)) {
                if (input == null) { throw new IOException("Image stream unavailable"); }
                byte[] buffer = new byte[65536];
                long total = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) { throw new IOException("Image import cancelled"); }
                    total += count;
                    if (total > MAX_FILE_BYTES) { throw new IOException("Image exceeds size limit"); }
                    output.write(buffer, 0, count);
                }
            }
            return new Image(file, decode(file));
        } catch (IOException | RuntimeException | OutOfMemoryError failure) {
            file.delete();
            throw failure;
        }
    }

    /** Power-of-two sampling limits both long edges and total decoded pixels. */
    public static int sampleSize(int width, int height) throws IOException {
        if (width <= 0 || height <= 0) { throw new IOException("Invalid image dimensions"); }
        int sample = 1;
        while (((long) width + sample - 1) / sample > MAX_EDGE
                || ((long) height + sample - 1) / sample > MAX_EDGE
                || (((long) width + sample - 1) / sample)
                * (((long) height + sample - 1) / sample) > MAX_PIXELS) {
            sample *= 2;
        }
        return sample;
    }

    public static Bitmap decode(File file) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), options);
        options.inSampleSize = sampleSize(options.outWidth, options.outHeight);
        options.inJustDecodeBounds = false;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        int orientation = ExifInterface.ORIENTATION_NORMAL;
        try {
            orientation = new ExifInterface(file).getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException ignored) {
            // Some decodable formats contain no supported EXIF metadata.
        }
        Bitmap bitmap = BitmapFactory.decodeFile(file.getPath(), options);
        if (bitmap == null) { throw new IOException("Image decode failed"); }
        try {
            Bitmap upright = orient(bitmap, orientation);
            if (upright != bitmap) { bitmap.recycle(); }
            return upright;
        } catch (RuntimeException | OutOfMemoryError failure) {
            bitmap.recycle();
            throw failure;
        }
    }

    public static Bitmap orient(Bitmap bitmap, int orientation) {
        Matrix matrix = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: matrix.setScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_180: matrix.setRotate(180); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: matrix.setScale(1, -1); break;
            case ExifInterface.ORIENTATION_TRANSPOSE:
                matrix.setRotate(90); matrix.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_90: matrix.setRotate(90); break;
            case ExifInterface.ORIENTATION_TRANSVERSE:
                matrix.setRotate(-90); matrix.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_270: matrix.setRotate(-90); break;
            default: return bitmap;
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), matrix, true);
    }

    public static File restoredCacheFile(Context context, String path) {
        if (path == null) { return null; }
        try {
            File file = new File(path).getCanonicalFile();
            File directory = new File(context.getCacheDir(), "ocr_images").getCanonicalFile();
            return directory.equals(file.getParentFile()) && file.getName().matches("ocr-[A-Za-z0-9_-]+\\.img")
                    && file.isFile() ? file : null;
        } catch (IOException ignored) { return null; }
    }
}
