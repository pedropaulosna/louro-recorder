package android.widget;
public class LinearLayout extends android.view.ViewGroup {
    public static final int VERTICAL = 1;
    public LinearLayout(android.content.Context c) { super(c); }
    public void setOrientation(int o) { throw new RuntimeException("stub"); }
    public static class LayoutParams extends android.view.ViewGroup.LayoutParams {
        public LayoutParams(int w, int h, float weight) { super(w, h); }
    }
}
