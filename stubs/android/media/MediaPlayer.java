package android.media;
public class MediaPlayer {
    public MediaPlayer() { throw new RuntimeException("stub"); }
    public void setDataSource(String path) throws java.io.IOException { throw new RuntimeException("stub"); }
    public void prepare() throws java.io.IOException { throw new RuntimeException("stub"); }
    public void start() { throw new RuntimeException("stub"); }
    public void pause() { throw new RuntimeException("stub"); }
    public boolean isPlaying() { throw new RuntimeException("stub"); }
    public int getDuration() { throw new RuntimeException("stub"); }
    public int getCurrentPosition() { throw new RuntimeException("stub"); }
    public void seekTo(int ms) { throw new RuntimeException("stub"); }
    public void release() { throw new RuntimeException("stub"); }
    public void setOnCompletionListener(OnCompletionListener l) { throw new RuntimeException("stub"); }
    public interface OnCompletionListener { void onCompletion(MediaPlayer mp); }
}
