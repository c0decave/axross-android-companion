package io.github.c0decave.axross.companion;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import io.github.c0decave.axross.companion.protocol.ErrorCode;
import io.github.c0decave.axross.companion.protocol.RequestException;
import io.github.c0decave.axross.companion.protocol.Thumbs;
import java.io.ByteArrayOutputStream;

/**
 * mms.thumbnail (revision 5, companion 0.3.1): an MMS picture decoded
 * sampled down (BitmapFactory's inSampleSize: never the full picture in
 * memory), scaled to the longest side asked for and encoded as a JPEG. The
 * sizes come from {@link Thumbs} (JVM-tested).
 */
final class Thumb {
    final byte[] jpeg;
    final int width;
    final int height;

    private Thumb(byte[] jpeg, int width, int height) {
        this.jpeg = jpeg;
        this.width = width;
        this.height = height;
    }

    static Thumb make(byte[] data, int maxSide) throws RequestException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new RequestException(ErrorCode.UNAVAILABLE, "the picture can't be decoded on the phone");
        }
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = Thumbs.sampleSize(bounds.outWidth, bounds.outHeight, maxSide);
        Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (b == null) {
            throw new RequestException(ErrorCode.UNAVAILABLE, "the picture can't be decoded on the phone");
        }
        Bitmap s = b;
        try {
            int[] size = Thumbs.fit(b.getWidth(), b.getHeight(), maxSide);
            if (size[0] != b.getWidth() || size[1] != b.getHeight()) {
                s = Bitmap.createScaledBitmap(b, size[0], size[1], true);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!s.compress(Bitmap.CompressFormat.JPEG, Thumbs.QUALITY, out)) {
                throw new RequestException(ErrorCode.INTERNAL, "the thumbnail could not be encoded");
            }
            return new Thumb(out.toByteArray(), s.getWidth(), s.getHeight());
        } finally {
            if (s != b) {
                s.recycle();
            }
            b.recycle();
        }
    }
}
