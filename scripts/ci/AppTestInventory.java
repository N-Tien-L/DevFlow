import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.platform.engine.discovery.ClassNameFilter;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

class AppTestInventory {
    public static void main(String[] args) throws Exception {
        var roots = Arrays.stream(args).skip(1).map(Path::of).collect(Collectors.toSet());
        var request = LauncherDiscoveryRequestBuilder.request()
                .selectors(DiscoverySelectors.selectClasspathRoots(roots))
                .filters(ClassNameFilter.includeClassNamePatterns(".*"))
                .build();
        var plan = LauncherFactory.create().discover(request);
        var classes = new TreeSet<String>();
        for (var engine : plan.getRoots()) {
            for (var candidate : plan.getDescendants(engine)) {
                if (candidate.getSource().orElse(null) instanceof ClassSource source
                        && plan.getChildren(candidate).stream().anyMatch(child ->
                                child.getSource().orElse(null) instanceof MethodSource)) {
                    classes.add(source.getClassName());
                }
            }
        }
        Files.write(Path.of(args[0]), classes);
    }
}
