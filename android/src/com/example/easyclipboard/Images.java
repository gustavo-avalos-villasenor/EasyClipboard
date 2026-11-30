package com.example.easyclipboard;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Arrays;

/**
 * Imágenes de «lo último copiado». También es el ContentProvider (solo lectura, no exportado) que sirve la imagen
 * recibida del PC: el portapapeles concede permiso de lectura a la app que pega (grantUriPermissions).
 */
public final class Images extends ContentProvider {
    static final String AUTHORITY = "com.example.easyclipboard.images";
    static final int MAX_PNG = 2 * 1024 * 1024;        // igual que los fijados de imagen en Windows
    static final int MAX_SOURCE = 32 * 1024 * 1024;    // lo que se acepta leer del origen antes de convertir
    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};

    static boolean isPng(byte[] b) { return b != null && b.length > 8 && Arrays.equals(Arrays.copyOf(b, 8), PNG); }

    /** Lee una imagen de cualquier app y la deja como PNG de hasta 2 MB (reduciendo la resolución si hace falta). */
    static byte[] readAsPng(ContentResolver cr, Uri uri) throws SyncException {
        byte[] src;
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) throw new SyncException("No se pudo abrir la imagen.");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
                if (out.size() > MAX_SOURCE) throw new SyncException("La imagen es demasiado grande.");
            }
            src = out.toByteArray();
        } catch (SyncException e) { throw e; }
        catch (SecurityException e) { throw new SyncException("Sin permiso para leer la imagen copiada."); }
        catch (Exception e) { throw new SyncException("No se pudo leer la imagen (" + e.getClass().getSimpleName() + ")."); }
        if (isPng(src) && src.length <= MAX_PNG) return src;
        Bitmap bmp = BitmapFactory.decodeByteArray(src, 0, src.length);
        if (bmp == null) throw new SyncException("El portapapeles no contiene una imagen legible.");
        try {
            for (int i = 0; i < 8; i++) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
                if (out.size() <= MAX_PNG) return out.toByteArray();
                double f = Math.max(0.3, Math.sqrt((double) MAX_PNG / out.size()) * 0.9);
                Bitmap smaller = Bitmap.createScaledBitmap(bmp, Math.max(1, (int) (bmp.getWidth() * f)), Math.max(1, (int) (bmp.getHeight() * f)), true);
                bmp.recycle();
                bmp = smaller;
            }
        } finally { bmp.recycle(); }
        throw new SyncException("No se pudo reducir la imagen a 2 MB.");
    }

    /** Guarda la imagen recibida (borra las anteriores) y devuelve su URI content://. */
    static Uri store(Context ctx, String id, byte[] png) throws SyncException {
        File dir = new File(ctx.getFilesDir(), "live");
        dir.mkdirs();
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) f.delete();
        String name = id.replaceAll("[^A-Za-z0-9]", "") + ".png";
        try (FileOutputStream o = new FileOutputStream(new File(dir, name))) { o.write(png); }
        catch (Exception e) { throw new SyncException("No se pudo guardar la imagen recibida."); }
        return Uri.parse("content://" + AUTHORITY + "/live/" + name);
    }

    private File file(Uri uri) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (name == null || !name.matches("[A-Za-z0-9]+\\.png") || !"live".equals(uri.getPathSegments().get(0)))
            throw new FileNotFoundException(String.valueOf(uri));
        File f = new File(new File(getContext().getFilesDir(), "live"), name);
        if (!f.isFile()) throw new FileNotFoundException(name);
        return f;
    }

    @Override public boolean onCreate() { return true; }

    @Override public String getType(Uri uri) { return "image/png"; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new SecurityException("solo lectura");
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri uri, String[] projection, String sel, String[] args, String order) {
        try {
            File f = file(uri);
            MatrixCursor c = new MatrixCursor(new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
            c.addRow(new Object[] {f.getName(), f.length()});
            return c;
        } catch (FileNotFoundException e) { return null; }
    }

    @Override public Uri insert(Uri uri, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
