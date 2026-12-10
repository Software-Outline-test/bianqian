package net.micode.notes;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import androidx.exifinterface.media.ExifInterface;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;

/** Test-APK-only provider. It generates fixtures and exposes no application or user files. */
public class OcrTestProvider extends ContentProvider {
    public static Uri image(String name) { return Uri.parse("content://net.micode.notes.test.ocr/" + name); }
    public boolean onCreate() { return true; }
    public String getType(Uri uri) { return "image/png"; }
    public Cursor query(Uri uri, String[] p, String s, String[] a, String o) { return null; }
    public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    public int update(Uri uri, ContentValues values, String s, String[] a) { return 0; }
    public int delete(Uri uri, String s, String[] a) { return 0; }

    @Override public synchronized ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (!"r".equals(mode) || !Arrays.asList("chinese.png", "blank.png", "large.png", "rotated.jpg",
                "corrupt.bin", "oversize.bin").contains(name)) {
            throw new FileNotFoundException("Unknown OCR fixture");
        }
        File file = new File(getContext().getCacheDir(), "ocr-fixture-" + name);
        try {
            if (!file.isFile()) { generate(file, name); }
        } catch (IOException failure) {
            file.delete();
            throw new FileNotFoundException("Cannot create OCR fixture");
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private void generate(File file, String name) throws IOException {
        if (name.endsWith(".bin")) {
            try (FileOutputStream stream = new FileOutputStream(file)) {
                if (name.equals("oversize.bin")) {
                    byte[] buffer = new byte[65536];
                    for (int i = 0; i < 513; i++) { stream.write(buffer); }
                } else {
                    stream.write(new byte[] {1, 2, 3, 4});
                }
            }
            return;
        }
        int width = name.equals("large.png") ? 4000 : 1400;
        int height = name.equals("large.png") ? 2000 : 800;
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(bitmap);
            canvas.drawColor(Color.WHITE);
            if (!name.equals("blank.png")) {
                Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                paint.setColor(Color.BLACK);
                paint.setTextSize(76);
                canvas.drawText("软件工程课程笔记", 80, 180, paint);
                canvas.drawText("学习计划 2026", 80, 340, paint);
                canvas.drawText("Hello Android 123", 80, 500, paint);
            }
            try (FileOutputStream stream = new FileOutputStream(file)) {
                if (!bitmap.compress(name.endsWith(".jpg") ? Bitmap.CompressFormat.JPEG
                        : Bitmap.CompressFormat.PNG, 95, stream)) { throw new IOException("Encode failed"); }
            }
        } finally { bitmap.recycle(); }
        if (name.equals("rotated.jpg")) {
            ExifInterface exif = new ExifInterface(file);
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(ExifInterface.ORIENTATION_ROTATE_90));
            exif.saveAttributes();
        }
    }
}
