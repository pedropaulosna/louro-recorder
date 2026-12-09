package android.media;
public class AudioTrack {
    public static final int MODE_STREAM = 1;
    public static final int WRITE_BLOCKING = 0;
    public static final int WRITE_NON_BLOCKING = 1;
    public static int getMinBufferSize(int a, int b, int c) { throw new RuntimeException("stub"); }
    public void play() { throw new RuntimeException("stub"); }
    public void pause() { throw new RuntimeException("stub"); }
    public void flush() { throw new RuntimeException("stub"); }
    public void stop() { throw new RuntimeException("stub"); }
    public void release() { throw new RuntimeException("stub"); }
    public int getState() { throw new RuntimeException("stub"); }
    public int write(byte[] d, int o, int n, int mode) { throw new RuntimeException("stub"); }
    public static class Builder {
        public Builder() { throw new RuntimeException("stub"); }
        public Builder setAudioAttributes(AudioAttributes a) { throw new RuntimeException("stub"); }
        public Builder setAudioFormat(AudioFormat f) { throw new RuntimeException("stub"); }
        public Builder setBufferSizeInBytes(int n) { throw new RuntimeException("stub"); }
        public Builder setTransferMode(int m) { throw new RuntimeException("stub"); }
        public AudioTrack build() { throw new RuntimeException("stub"); }
    }
}
