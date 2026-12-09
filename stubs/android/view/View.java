package android.view;
public class View {
    public static final int VISIBLE = 0;
    public static final int GONE = 8;
    public View(android.content.Context c) { throw new RuntimeException("stub"); }
    public void setOnClickListener(OnClickListener l) { throw new RuntimeException("stub"); }
    public void setPadding(int l, int t, int r, int b) { throw new RuntimeException("stub"); }
    public void setEnabled(boolean e) { throw new RuntimeException("stub"); }
    public void setFitsSystemWindows(boolean f) { throw new RuntimeException("stub"); }
    public void setVisibility(int v) { throw new RuntimeException("stub"); }
    public interface OnClickListener { void onClick(View v); }
}
