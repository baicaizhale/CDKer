package org.baicaizhale.CDKer.library;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.util.Map.entry;

/**
 * 按需下载的可选依赖组，坐标为 Maven group:artifact:version。
 * 与 FakePlayer-CE 保持相同的下载/隔离策略：仅在功能开启时下载到 plugins/CDKer/libs。
 *
 * <p>每个坐标都固定了 SHA-256（取自 Maven Central 官方产物）。下载/复用缓存时逐字节校验，
 * 防止自定义镜像被投毒或下载被劫持后把恶意 jar 加载进服务器。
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

    /** 坐标 -> Maven Central 官方产物的 SHA-256（小写 hex）。 */
    private static final Map<String, String> CHECKSUMS = Map.ofEntries(
            entry("org.jboss.logging:jboss-logging:3.6.2.Final",
                    "f423e07bffce73bf2b6cc872f30981c06fe9cfd5a86a0b4f5fbdd11cfe0148e0"),
            entry("org.jboss.xnio:xnio-api:3.8.16.Final",
                    "3572098fe1687dabd90f0222080fb158f63ca771c42ef1d39974434849f78bc4"),
            entry("org.jboss.xnio:xnio-nio:3.8.16.Final",
                    "cee1ad9674ff4615f492a314a986c77b7c223ae03255c77aacc60c6cea62d59c"),
            entry("org.jboss.threads:jboss-threads:3.9.2",
                    "ac0fd044686122014143267d3688245852ca07c6c4474320c9172062a5af6634"),
            entry("org.wildfly.common:wildfly-common:2.0.1",
                    "fa4a710db7ae3e598a5f41639eb54e9f7b09de5fd0f58f56bd6070f21d956374"),
            entry("org.wildfly.client:wildfly-client-config:1.0.1.Final",
                    "80a4e963ce94ebb043ecb0f2c0e77d327f23dc87d81350b863752eedfa2c3bb3"),
            entry("io.smallrye.common:smallrye-common-annotation:2.14.0",
                    "3c7fdeac90ed7acf97b03eb63d8e3286e9f0fa66c8450613d3453645725db010"),
            entry("io.smallrye.common:smallrye-common-constraint:2.14.0",
                    "10bb72443594c780a80e011c7b5a1ca246e13860447cce278b6ebc448baddfce"),
            entry("io.smallrye.common:smallrye-common-cpu:2.14.0",
                    "1ee21c46d9c0b8cbdd1e489683fbd9976c0dce93b8e5a5af0543997577eb9969"),
            entry("io.smallrye.common:smallrye-common-expression:2.14.0",
                    "a17c1b4bf2366e2bc98cda96f4d0d5acc0c2cdbfa4341a592254ffb63cbb5253"),
            entry("io.smallrye.common:smallrye-common-function:2.14.0",
                    "f0e0c6c213c40665b3c29cede733f668f37e38aa5f3ab4335c55191fdc0c359d"),
            entry("io.smallrye.common:smallrye-common-net:2.14.0",
                    "e82e4184532b5e2ac59b5ebb4ba2b14e31ca8164b4060dd8fd4315648ca09d22"),
            entry("io.smallrye.common:smallrye-common-os:2.14.0",
                    "7f8b361b789ad1ec6066fe0bad7f6f75a1052d8eeb98535a6228bb92396380bc"),
            entry("io.smallrye.common:smallrye-common-ref:2.14.0",
                    "11cc65375d0ce0214c0a056a4964fc4791df4c4624747e45eca57d006deb502f"),
            entry("io.undertow:undertow-core:2.4.4.Final",
                    "335f142f1e0a8b47f1c2a3c03a1c45de369d82217cfc6bd227c9a158ce2a29be"));

    private final Set<String> prefixes;
    private final Set<String> exactClasses;
    private final List<String> coordinates;

    LibrarySet(Set<String> prefixes, Set<String> exactClasses, List<String> coordinates) {
        this.prefixes = prefixes;
        this.exactClasses = exactClasses;
        this.coordinates = coordinates;
    }

    // 防御：新增坐标时若忘记登记校验和，立即失败，避免留下无校验的下载入口
    static {
        for (LibrarySet set : values()) {
            for (String coordinate : set.coordinates) {
                if (!CHECKSUMS.containsKey(coordinate)) {
                    throw new ExceptionInInitializerError("Missing SHA-256 for library: " + coordinate);
                }
            }
        }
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

    /** 返回该坐标固定的 SHA-256；坐标写死在本枚举内，未知坐标直接拒绝。 */
    public String checksum(String coordinate) {
        String checksum = CHECKSUMS.get(coordinate);
        if (checksum == null) {
            throw new IllegalArgumentException("No checksum registered for library: " + coordinate);
        }
        return checksum;
    }
}
