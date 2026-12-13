package org.baicaizhale.CDKer.library;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.Set;

/** 只对可选依赖自身使用子优先加载，其余类仍交给插件类加载器，避免与服务端自带类冲突。 */
final class LibraryClassLoader extends URLClassLoader {

    private final Set<String> prefixes;
    private final Set<String> exactClasses;

    LibraryClassLoader(URL[] urls, ClassLoader parent, Set<String> prefixes, Set<String> exactClasses) {
        super(urls, parent);
        this.prefixes = prefixes;
        this.exactClasses = exactClasses;
    }

    private boolean childFirst(String name) {
        if (exactClasses.contains(name)) {
            return true;
        }
        for (String prefix : prefixes) {
            if (name.startsWith(prefix + ".")) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (!childFirst(name)) {
            return super.loadClass(name, resolve);
        }
        Class<?> loaded = findLoadedClass(name);
        if (loaded == null) {
            try {
                loaded = findClass(name);
            } catch (ClassNotFoundException e) {
                loaded = super.loadClass(name, false);
            }
        }
        if (resolve) {
            resolveClass(loaded);
        }
        return loaded;
    }
}
