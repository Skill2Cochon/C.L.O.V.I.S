package app.clovis.pocket;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/** Réduit une image (plus grand côté 1600 px, JPEG 85) avant envoi. */
final class ImageShrinker {
    private static final String MIME_JPEG = "image/jpeg";

    /** Résultat : octets, nom et type MIME à envoyer. */
    static final class Result {
        final byte[] bytes;
        final String name;
        final String mime;

        Result(byte[] bytes, String name, String mime) {
            this.bytes = bytes;
            this.name = name;
            this.mime = mime;
        }
    }

    private ImageShrinker() {
    }

    /** Renvoie null si l'image ne peut pas être décodée (elle sera alors envoyée telle quelle). */
    static Result shrink(byte[] source, String name) {
        Bitmap decoded = decode(source);
        if (decoded == null) {
            return null;
        }
        Bitmap scaled = null;
        try {
            scaled = scaleAndRotate(decoded, rotationDegrees(source));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!scaled.compress(Bitmap.CompressFormat.JPEG, Config.JPEG_QUALITY, out)) {
                return null;
            }
            return new Result(out.toByteArray(), jpegName(name), MIME_JPEG);
        } finally {
            if (scaled != null && scaled != decoded) {
                scaled.recycle();
            }
            decoded.recycle();
        }
    }

    private static Bitmap decode(byte[] source) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(source, 0, source.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        int sample = 1;
        int longest = Math.max(bounds.outWidth, bounds.outHeight);
        while (longest / (sample * 2) >= Config.MAX_IMAGE_SIDE) {
            sample *= 2;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(source, 0, source.length, options);
    }

    private static Bitmap scaleAndRotate(Bitmap bitmap, int degrees) {
        float scale = Math.min(1f, (float) Config.MAX_IMAGE_SIDE / Math.max(bitmap.getWidth(), bitmap.getHeight()));
        if (scale == 1f && degrees == 0) {
            return bitmap;
        }
        Matrix matrix = new Matrix();
        matrix.postScale(scale, scale);
        matrix.postRotate(degrees);
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), matrix, true);
    }

    private static int rotationDegrees(byte[] source) {
        try {
            ExifInterface exif = new ExifInterface(new ByteArrayInputStream(source));
            switch (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                case ExifInterface.ORIENTATION_ROTATE_90:
                    return 90;
                case ExifInterface.ORIENTATION_ROTATE_180:
                    return 180;
                case ExifInterface.ORIENTATION_ROTATE_270:
                    return 270;
                default:
                    return 0;
            }
        } catch (IOException e) {
            return 0;
        }
    }

    private static String jpegName(String name) {
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        return base + ".jpg";
    }
}
