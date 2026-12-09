package android.widget;
public class SeekBar extends android.view.View {
    public SeekBar(android.content.Context c) { super(c); }
    public void setOnSeekBarChangeListener(OnSeekBarChangeListener l) { throw new RuntimeException("stub"); }
    public synchronized void setMax(int m) { throw new RuntimeException("stub"); }
    public synchronized void setProgress(int p) { throw new RuntimeException("stub"); }
    public synchronized int getProgress() { throw new RuntimeException("stub"); }
    public interface OnSeekBarChangeListener {
        void onProgressChanged(SeekBar s, int p, boolean fromUser);
        void onStartTrackingTouch(SeekBar s);
        void onStopTrackingTouch(SeekBar s);
    }
}
