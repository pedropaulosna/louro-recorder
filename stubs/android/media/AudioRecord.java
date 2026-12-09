package android.media;
public class AudioRecord {
    public static int getMinBufferSize(int a, int b, int c) { throw new RuntimeException("stub"); }
    public void startRecording() { throw new RuntimeException("stub"); }
    public void stop() { throw new RuntimeException("stub"); }
    public void release() { throw new RuntimeException("stub"); }
    public int getRecordingState() { throw new RuntimeException("stub"); }
    public int read(byte[] d, int o, int n) { throw new RuntimeException("stub"); }
    public static class Builder {
        public Builder() { throw new RuntimeException("stub"); }
        public Builder setContext(android.content.Context c) { throw new RuntimeException("stub"); }
        public Builder setAudioSource(int s) { throw new RuntimeException("stub"); }
        public Builder setAudioFormat(AudioFormat f) { throw new RuntimeException("stub"); }
        public Builder setBufferSizeInBytes(int n) { throw new RuntimeException("stub"); }
        public AudioRecord build() { throw new RuntimeException("stub"); }
    }
}
