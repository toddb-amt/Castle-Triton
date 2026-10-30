package castech.emvtxn;

/**
 * AMT-05 (6.2.23): what the amount screen holds for one customer, the typed {@link CentsEntry} and
 * whether it is a preset untouched (charged exactly, review C1). Pure Java, pinned by
 * AmountEntrySessionTest. {@link #onShown()} starts every showing empty: MainActivity.navigateToPage
 * calls it, because the pager keeps the fragment (and this object) alive while it tears down the
 * view, and the old setUserVisibleHint reset is skipped while the fragment is detached.
 */
public final class AmountEntrySession {

    private final CentsEntry entry = new CentsEntry();
    private boolean fromPreset;

    /** A new showing of the amount screen: nothing typed, no preset. */
    public void onShown() { clear(); }

    /** True when the digit was taken (see {@link CentsEntry#digit}); a taken digit makes it typed. */
    public boolean digit(int d) {
        if (!entry.digit(d)) return false;
        fromPreset = false;
        return true;
    }

    public void backspace() {
        entry.backspace();
        fromPreset = false;
    }

    public void clear() {
        entry.clear();
        fromPreset = false;
    }

    public void preset(long cents) {
        entry.set(cents);
        fromPreset = true;
    }

    public long cents() { return entry.cents(); }

    public boolean isEmpty() { return entry.isEmpty(); }

    public boolean fromPreset() { return fromPreset; }

    public String text() { return entry.text(); }
}
