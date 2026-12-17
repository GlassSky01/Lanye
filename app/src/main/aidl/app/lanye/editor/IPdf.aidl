package app.lanye.editor;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;

interface IPdf {
    int open(in ParcelFileDescriptor source);
    Bundle page(int index, int width, in ParcelFileDescriptor output);
}
