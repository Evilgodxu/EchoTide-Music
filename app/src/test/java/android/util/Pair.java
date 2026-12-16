package android.util;

/**
 * 单元测试环境里 android.jar 的 Pair 被桩成返回默认值，Media3 分片提取器依赖它做 trex 解析；
 * 测试源集提供同名实现覆盖桩类，仅用于 JVM 对照测试。
 */
public class Pair<F, S> {
    public final F first;
    public final S second;

    public Pair(F first, S second) {
        this.first = first;
        this.second = second;
    }

    public static <A, B> Pair<A, B> create(A a, B b) {
        return new Pair<>(a, b);
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof Pair<?, ?> other)) return false;
        return java.util.Objects.equals(first, other.first)
            && java.util.Objects.equals(second, other.second);
    }

    @Override
    public int hashCode() {
        return (first == null ? 0 : first.hashCode()) ^ (second == null ? 0 : second.hashCode());
    }

    @Override
    public String toString() {
        return "Pair{" + first + " " + second + "}";
    }
}