package org.baicaizhale.CDKer.library;

import java.util.List;
import java.util.Set;

/**
 * 按需下载的可选依赖组，坐标为 Maven group:artifact:version。
 * 与 FakePlayer-CE 保持相同的下载/隔离策略：仅在功能开启时下载到 plugins/CDKer/libs。
 */
public enum LibrarySet {
    UNDERTOW(
            Set.of("io.undertow", "org.xnio", "org.jboss", "org.wildfly", "io.smallrye"),
            Set.of("org.baicaizhale.CDKer.http.UndertowExchange"),
            List.of(
                    "org.jboss.logging:jboss-logging:3.6.2.Final",
                    "org.jboss.xnio:xnio-api:3.8.16.Final",
                    "org.jboss.xnio:xnio-nio:3.8.16.Final",
                    "org.jboss.threads:jboss-threads:3.9.2",
                    "org.wildfly.common:wildfly-common:2.0.1",
                    "org.wildfly.client:wildfly-client-config:1.0.1.Final",
                    "io.smallrye.common:smallrye-common-annotation:2.14.0",
                    "io.smallrye.common:smallrye-common-constraint:2.14.0",
                    "io.smallrye.common:smallrye-common-cpu:2.14.0",
                    "io.smallrye.common:smallrye-common-expression:2.14.0",
                    "io.smallrye.common:smallrye-common-function:2.14.0",
                    "io.smallrye.common:smallrye-common-net:2.14.0",
                    "io.smallrye.common:smallrye-common-os:2.14.0",
                    "io.smallrye.common:smallrye-common-ref:2.14.0",
                    "io.undertow:undertow-core:2.4.4.Final"));

    private final Set<String> prefixes;
    private final Set<String> exactClasses;
    private final List<String> coordinates;

    LibrarySet(Set<String> prefixes, Set<String> exactClasses, List<String> coordinates) {
        this.prefixes = prefixes;
        this.exactClasses = exactClasses;
        this.coordinates = coordinates;
    }

    public Set<String> prefixes() {
        return prefixes;
    }

    public Set<String> exactClasses() {
        return exactClasses;
    }

    public List<String> coordinates() {
        return coordinates;
    }
}
