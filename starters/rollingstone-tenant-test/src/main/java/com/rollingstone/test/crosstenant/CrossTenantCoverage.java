package com.rollingstone.test.crosstenant;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.aop.support.AopUtils;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.core.type.filter.RegexPatternTypeFilter;
import org.springframework.util.ClassUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * The DEV-02 control 5 coverage gate: enumerates every request handler, every Spring Data repository and every public
 * method of {@code @TenantScopedSqlAccess} beans in the application, and fails if any lacks a {@link CrossTenantTest}.
 *
 * <p>Implements: DEV-02 control 5 ("CI fails when an endpoint or repository has no such test"); docs/plan/PHASE-2-FOUNDATION.md
 * §2.3 "Coverage gate".
 */
public final class CrossTenantCoverage {

    private CrossTenantCoverage() {
    }

    public record Report(Set<String> required, Set<String> covered, Set<String> missing) {
    }

    /**
     * @param context the running application context
     * @param applicationPackage only handlers and beans in this package count (e.g. {@code com.rollingstone.inventory})
     * @param testPackage where to look for {@link CrossTenantTest} methods
     */
    public static Report analyze(ApplicationContext context, String applicationPackage, String testPackage) {
        Set<String> required = new TreeSet<>();
        for (RequestMappingHandlerMapping mapping : context.getBeansOfType(RequestMappingHandlerMapping.class).values()) {
            for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : mapping.getHandlerMethods().entrySet()) {
                if (entry.getValue().getBeanType().getName().startsWith(applicationPackage)) {
                    required.addAll(endpointKeys(entry.getKey()));
                }
            }
        }
        // Services with JDBC only (no Spring Data) have no repositories to cover.
        if (ClassUtils.isPresent("org.springframework.data.repository.support.Repositories",
                CrossTenantCoverage.class.getClassLoader())) {
            required.addAll(SpringDataRepositories.under(context, applicationPackage));
        }
        for (Object bean : context.getBeansWithAnnotation(TenantScopedSqlAccess.class).values()) {
            Class<?> type = AopUtils.getTargetClass(bean);
            if (type.getName().startsWith(applicationPackage)) {
                for (Method method : type.getDeclaredMethods()) {
                    if (Modifier.isPublic(method.getModifiers()) && !method.isSynthetic()) {
                        required.add("sql " + type.getSimpleName() + "#" + method.getName());
                    }
                }
            }
        }
        Set<String> covered = coveredBy(testPackage);
        Set<String> missing = new TreeSet<>(required);
        missing.removeAll(covered);
        return new Report(required, covered, missing);
    }

    /** Fails with the list of uncovered endpoints, repositories and SQL methods. */
    public static void assertComplete(ApplicationContext context, String applicationPackage, String testPackage) {
        Report report = analyze(context, applicationPackage, testPackage);
        if (report.required().isEmpty()) {
            throw new AssertionError("No endpoints or repositories found under " + applicationPackage);
        }
        if (!report.missing().isEmpty()) {
            throw new AssertionError("Missing @CrossTenantTest coverage (DEV-02 control 5):\n  "
                    + String.join("\n  ", report.missing()));
        }
    }

    static Set<String> endpointKeys(RequestMappingInfo info) {
        Set<String> keys = new TreeSet<>();
        Set<String> patterns = info.getPathPatternsCondition() != null
                ? info.getPathPatternsCondition().getPatternValues() : info.getPatternValues();
        info.getMethodsCondition().getMethods().forEach(method ->
                patterns.forEach(pattern -> keys.add(method.name() + " " + pattern)));
        return keys;
    }

    static Set<String> coveredBy(String testPackage) {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(
                    org.springframework.beans.factory.annotation.AnnotatedBeanDefinition definition) {
                return true;
            }
        };
        scanner.addIncludeFilter(new RegexPatternTypeFilter(java.util.regex.Pattern.compile(".*")));
        scanner.addExcludeFilter(new AnnotationTypeFilter(Deprecated.class));
        Set<String> covered = new TreeSet<>();
        scanner.findCandidateComponents(testPackage).forEach(definition -> {
            Class<?> type = ClassUtils.resolveClassName(definition.getBeanClassName(), CrossTenantCoverage.class.getClassLoader());
            for (Method method : type.getDeclaredMethods()) {
                CrossTenantTest annotation = method.getAnnotation(CrossTenantTest.class);
                if (annotation != null) {
                    covered.addAll(Arrays.asList(annotation.endpoints()));
                    Arrays.stream(annotation.repositories()).forEach(repo -> covered.add("repository " + repo.getName()));
                    Arrays.stream(annotation.sqlAccess()).forEach(sql -> covered.add("sql " + sql));
                }
            }
        });
        return covered;
    }

    /** Kept apart so this class loads without Spring Data on the classpath. */
    private static final class SpringDataRepositories {

        static Set<String> under(ApplicationContext context, String applicationPackage) {
            Set<String> required = new TreeSet<>();
            org.springframework.data.repository.support.Repositories repositories =
                    new org.springframework.data.repository.support.Repositories(context);
            for (Class<?> domainType : repositories) {
                repositories.getRepositoryInformationFor(domainType).ifPresent(info -> {
                    if (info.getRepositoryInterface().getName().startsWith(applicationPackage)) {
                        required.add("repository " + info.getRepositoryInterface().getName());
                    }
                });
            }
            return required;
        }
    }
}
