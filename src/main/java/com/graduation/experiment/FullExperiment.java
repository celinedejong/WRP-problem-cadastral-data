/** Comments by AI, This class runs the full experiment across multiple datasets. */
package com.graduation.experiment;

import com.graduation.io.DataLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/** Runs the five-dataset experiment directly from a Java IDE. */
public final class FullExperiment {
    private FullExperiment() { }

    /** Prepare and measure each dataset in fresh JVMs, as in the PowerShell full runner. */
    public static void main(String[] args) throws Exception {
        var options = DataLayout.arguments(args, Set.of("data-root"));
        Path data = options.containsKey("data-root")
                ? Path.of(options.get("data-root")).toAbsolutePath() : DataLayout.findDataRoot();
        // A Java argument file handles spaces and long Maven classpaths on Windows.
        Path classpath = Files.createTempFile("wrp-classpath-", ".args");
        try {
            String cp = System.getProperty("java.class.path").replace("\\", "\\\\").replace("\"", "\\\"");
            Files.writeString(classpath, "-classpath\n\"" + cp + "\"\n");
            for (String region : List.of("test1", "test2", "test3", "test4", "test5")) {
                run(PrepareExperiments.class, region, data, classpath);
                run(DatasetExperiment.class, region, data, classpath);
            }
        } finally {
            Files.deleteIfExists(classpath);
        }
    }

    /** Wait for a stage to finish before advancing to the next region or measurement. */
    private static void run(Class<?> entry, String region, Path data, Path classpath) throws Exception {
        String binary = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        Path java = Path.of(System.getProperty("java.home"), "bin", binary);
        System.out.println(entry.getSimpleName() + " / " + region);
        var child = new ProcessBuilder(java.toString(), "-Xmx8g", "-Dwrp.ch.threads=4",
                "@" + classpath, entry.getName(), "--region", region, "--data-root", data.toString())
                .inheritIO().start();
        Thread shutdown = new Thread(child::destroy);
        Runtime.getRuntime().addShutdownHook(shutdown);
        try {
            int status = child.waitFor();
            if (status != 0) throw new IllegalStateException(entry.getSimpleName() + " failed for " + region + " (exit " + status + ")");
        } finally {
            child.destroy();
            Runtime.getRuntime().removeShutdownHook(shutdown);
        }
    }
}
