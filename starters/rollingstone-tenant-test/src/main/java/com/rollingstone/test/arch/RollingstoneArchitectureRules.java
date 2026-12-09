package com.rollingstone.test.arch;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import java.util.List;
import java.util.Set;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;

/**
 * Architecture rules every Rollingstone service runs against its own classes.
 *
 * <p>Implements: docs/plan/PHASE-2-FOUNDATION.md §1 "ArchUnit rules", §2.2 "Paths the filter does not cover";
 * DEV-02 controls 3 and 6; FEDRAMP §4 "Passwords", §5 "Authorization", "Enforcement", §7.
 */
public final class RollingstoneArchitectureRules {

    static final String TENANT_SCOPED_SQL_ACCESS = "com.rollingstone.tenant.TenantScopedSqlAccess";
    static final String PRE_AUTHORIZE = "org.springframework.security.access.prepost.PreAuthorize";
    static final String REQUEST_MAPPING = "org.springframework.web.bind.annotation.RequestMapping";
    static final Set<String> CONTROLLERS = Set.of("org.springframework.web.bind.annotation.RestController",
            "org.springframework.stereotype.Controller");
    static final Set<String> SQL_TYPES = Set.of(
            "org.springframework.jdbc.core.JdbcTemplate",
            "org.springframework.jdbc.core.JdbcOperations",
            "org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate",
            "org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations",
            "org.springframework.jdbc.core.simple.JdbcClient",
            "org.springframework.jdbc.core.simple.SimpleJdbcInsert",
            "java.sql.Connection",
            "java.sql.Statement",
            "java.sql.PreparedStatement");
    static final Set<String> UNSCOPED_QUERY_METHODS = Set.of("createNativeQuery", "createNativeMutationQuery",
            "createMutationQuery", "executeUpdate");

    private RollingstoneArchitectureRules() {
    }

    /** FEDRAMP §4 "Passwords": PBKDF2 only; no bcrypt, scrypt, argon2 or legacy digest encoders. */
    public static final ArchRule NO_NON_FIPS_PASSWORD_ENCODERS = noClasses().should().dependOnClassesThat()
            .haveNameMatching("org\\.springframework\\.security\\.crypto\\.(bcrypt\\.BCryptPasswordEncoder"
                    + "|scrypt\\.SCryptPasswordEncoder|argon2\\.Argon2PasswordEncoder|factory\\.PasswordEncoderFactories"
                    + "|password\\.(StandardPasswordEncoder|MessageDigestPasswordEncoder|Md4PasswordEncoder"
                    + "|LdapShaPasswordEncoder|NoOpPasswordEncoder))")
            .because("FEDRAMP §4 \"Passwords\" and §7 allow only FIPS-approved PBKDF2 password hashing");

    /** FEDRAMP §7: no direct MessageDigest (keeps MD5/SHA-1 out); use FipsDigests. */
    public static final ArchRule NO_DIRECT_MESSAGE_DIGEST = noClasses()
            .that().resideOutsideOfPackage("com.rollingstone.security.fips..")
            .should().callMethodWhere(callTo("java.security.MessageDigest", "getInstance"))
            .orShould().dependOnClassesThat().haveFullyQualifiedName("org.springframework.util.DigestUtils")
            .orShould().dependOnClassesThat().haveFullyQualifiedName("org.apache.commons.codec.digest.DigestUtils")
            .because("FEDRAMP §7: hashing goes through com.rollingstone.security.fips.FipsDigests (SHA-2 on BC-FIPS)");

    /** FEDRAMP §5 "Authorization": deny by default; every handler method declares its authorization. */
    public static final ArchRule HANDLERS_REQUIRE_PRE_AUTHORIZE = methods()
            .that().areDeclaredInClassesThat(annotatedWithAny(CONTROLLERS))
            .and(metaAnnotatedWith(REQUEST_MAPPING))
            .should().beAnnotatedWith(PRE_AUTHORIZE)
            .because("FEDRAMP §5 \"Authorization\": every handler method needs @PreAuthorize");

    /** DEV-02 control 3: native SQL, JDBC and bulk JPQL only inside @TenantScopedSqlAccess classes. */
    public static final ArchRule UNSCOPED_SQL_ONLY_IN_TENANT_SCOPED_SQL_ACCESS = classes()
            .that(useSqlOutsideTheHibernateFilter())
            .should().beAnnotatedWith(TENANT_SCOPED_SQL_ACCESS)
            .because("DEV-02 control 3: paths the Hibernate tenant filter does not cover must be explicit and reviewed");

    /** DEV-02 control 3: Spring Data @Modifying or native @Query methods only in @TenantScopedSqlAccess types. */
    public static final ArchRule MODIFYING_AND_NATIVE_QUERIES_ONLY_IN_TENANT_SCOPED_SQL_ACCESS = methods()
            .that(modifyingOrNativeQuery())
            .should().beDeclaredInClassesThat().areAnnotatedWith(TENANT_SCOPED_SQL_ACCESS)
            .allowEmptyShould(true)
            .because("DEV-02 control 3: bulk and native queries bypass the Hibernate tenant filter");

    /** DEV-02 control 3: every public method of an annotated class takes the tenant explicitly. */
    public static final ArchRule TENANT_SCOPED_SQL_METHODS_TAKE_THE_TENANT = methods()
            .that().areDeclaredInClassesThat().areAnnotatedWith(TENANT_SCOPED_SQL_ACCESS)
            .and().arePublic()
            .and().doNotHaveModifier(JavaModifier.SYNTHETIC)
            .should(takeTheTenantAsAParameter())
            .allowEmptyShould(true)
            .because("DEV-02 control 3: the tenant predicate must come from an explicit TenantKey or TenantPartition");

    /** DEV-02 control 6: no raw cache keys; use TenantScopedKeys. */
    public static final ArchRule NO_RAW_CACHE_ACCESS = noClasses()
            .that().resideOutsideOfPackage("com.rollingstone.tenant..")
            .should().dependOnClassesThat().haveFullyQualifiedName("org.springframework.cache.Cache")
            .because("DEV-02 control 6; WMS §14 \"Isolation\": cache keys are tenant-prefixed via TenantScopedKeys");

    public static List<ArchRule> all() {
        return List.of(NO_NON_FIPS_PASSWORD_ENCODERS, NO_DIRECT_MESSAGE_DIGEST, HANDLERS_REQUIRE_PRE_AUTHORIZE,
                UNSCOPED_SQL_ONLY_IN_TENANT_SCOPED_SQL_ACCESS, MODIFYING_AND_NATIVE_QUERIES_ONLY_IN_TENANT_SCOPED_SQL_ACCESS,
                TENANT_SCOPED_SQL_METHODS_TAKE_THE_TENANT, NO_RAW_CACHE_ACCESS);
    }

    static DescribedPredicate<JavaMethodCall> callTo(String owner, String name) {
        return DescribedPredicate.describe("call to " + owner + "." + name,
                call -> call.getTargetOwner().getName().equals(owner) && call.getName().equals(name));
    }

    static DescribedPredicate<JavaClass> annotatedWithAny(Set<String> annotations) {
        return DescribedPredicate.describe("annotated with any of " + annotations,
                javaClass -> annotations.stream().anyMatch(javaClass::isAnnotatedWith));
    }

    static DescribedPredicate<JavaMethod> metaAnnotatedWith(String annotation) {
        return DescribedPredicate.describe("meta-annotated with " + annotation,
                method -> method.isAnnotatedWith(annotation) || method.isMetaAnnotatedWith(annotation));
    }

    static DescribedPredicate<JavaClass> useSqlOutsideTheHibernateFilter() {
        return DescribedPredicate.describe("use JDBC, native SQL or bulk JPQL", javaClass ->
                javaClass.getDirectDependenciesFromSelf().stream()
                        .anyMatch(dependency -> SQL_TYPES.contains(dependency.getTargetClass().getName()))
                || javaClass.getMethodCallsFromSelf().stream()
                        .anyMatch(call -> UNSCOPED_QUERY_METHODS.contains(call.getName())
                                && (call.getTargetOwner().isAssignableTo("jakarta.persistence.EntityManager")
                                        || call.getTargetOwner().isAssignableTo("jakarta.persistence.Query")
                                        || call.getTargetOwner().isAssignableTo("org.hibernate.query.MutationQuery")
                                        || call.getTargetOwner().isAssignableTo("org.hibernate.Session"))));
    }

    static DescribedPredicate<JavaMethod> modifyingOrNativeQuery() {
        return DescribedPredicate.describe("@Modifying or native @Query", method ->
                method.isAnnotatedWith("org.springframework.data.jpa.repository.Modifying")
                || method.getAnnotations().stream()
                        .filter(annotation -> annotation.getRawType().getName()
                                .equals("org.springframework.data.jpa.repository.Query"))
                        .anyMatch(RollingstoneArchitectureRules::isNative)
                || method.isAnnotatedWith("org.springframework.data.jpa.repository.NativeQuery"));
    }

    private static boolean isNative(JavaAnnotation<?> annotation) {
        return Boolean.TRUE.equals(annotation.get("nativeQuery").orElse(Boolean.FALSE));
    }

    static ArchCondition<JavaMethod> takeTheTenantAsAParameter() {
        return new ArchCondition<>("take a TenantKey or TenantPartition parameter") {
            @Override
            public void check(JavaMethod method, ConditionEvents events) {
                boolean ok = method.getRawParameterTypes().stream().anyMatch(type ->
                        type.isAssignableTo("com.rollingstone.tenant.TenantKey")
                        || type.isAssignableTo("com.rollingstone.tenant.TenantPartition"));
                events.add(new SimpleConditionEvent(method, ok, method.getFullName()
                        + (ok ? " takes" : " does not take") + " the tenant explicitly"));
            }
        };
    }
}
