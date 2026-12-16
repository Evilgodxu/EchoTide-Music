package android.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 单元测试环境里 android.jar 的 SparseArray 是桩类，Media3 分片提取器用下标存储轨道与默认样本参数；
 * 测试源集提供最小可用实现覆盖桩类，仅用于 JVM 对照测试。
 */
public class SparseArray<E> {
    private final TreeMap<Integer, E> map = new TreeMap<>();

    public SparseArray() {
    }

    public SparseArray(int initialCapacity) {
    }

    public void put(int key, E value) {
        if (value == null) {
            map.remove(key);
        } else {
            map.put(key, value);
        }
    }

    public void append(int key, E value) {
        map.put(key, value);
    }

    public E get(int key) {
        return map.get(key);
    }

    public E get(int key, E valueIfKeyNotFound) {
        return map.containsKey(key) ? map.get(key) : valueIfKeyNotFound;
    }

    public void delete(int key) {
        map.remove(key);
    }

    public void remove(int key) {
        map.remove(key);
    }

    public void clear() {
        map.clear();
    }

    public int size() {
        return map.size();
    }

    public boolean contains(int key) {
        return map.containsKey(key);
    }

    public int indexOfKey(int key) {
        int index = 0;
        for (Integer candidate : map.keySet()) {
            if (candidate == key) return index;
            index++;
        }
        return -1;
    }

    public int indexOfValue(E value) {
        int index = 0;
        for (E candidate : map.values()) {
            if (candidate == value) return index;
            index++;
        }
        return -1;
    }

    public int keyAt(int index) {
        int current = 0;
        for (Integer key : map.keySet()) {
            if (current++ == index) return key;
        }
        throw new ArrayIndexOutOfBoundsException(index);
    }

    public E valueAt(int index) {
        int current = 0;
        for (E value : map.values()) {
            if (current++ == index) return value;
        }
        throw new ArrayIndexOutOfBoundsException(index);
    }

    public void setValueAt(int index, E value) {
        int current = 0;
        for (Map.Entry<Integer, E> entry : map.entrySet()) {
            if (current++ == index) {
                entry.setValue(value);
                return;
            }
        }
    }

    public List<E> valuesSnapshot() {
        return new ArrayList<>(map.values());
    }
}