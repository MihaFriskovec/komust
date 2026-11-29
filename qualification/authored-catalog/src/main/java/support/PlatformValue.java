package support;
public final class PlatformValue {
    public int calls;
    private final String value;
    public PlatformValue(String value) { this.value = value; }
    public String javaValue() { calls++; return value; }
}
