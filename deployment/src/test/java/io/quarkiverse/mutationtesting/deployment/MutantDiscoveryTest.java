package io.quarkiverse.mutationtesting.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jboss.jandex.DotName;
import org.jboss.jandex.Index;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.quarkiverse.mutationtesting.runtime.ActiveMutant;
import io.quarkiverse.mutationtesting.runtime.Mutant;
import io.quarkiverse.mutationtesting.runtime.Switchability;
import io.quarkiverse.mutationtesting.test.discovery.Constraints;
import io.quarkiverse.mutationtesting.test.discovery.OrderService;
import io.quarkiverse.mutationtesting.test.discovery.OrderServiceTest;
import io.quarkiverse.mutationtesting.test.discovery.Overloads;
import io.quarkiverse.mutationtesting.test.discovery.PermittedResource;
import io.quarkiverse.mutationtesting.test.discovery.PolicedResource;
import io.quarkiverse.mutationtesting.test.discovery.RoleChecks;
import io.quarkiverse.mutationtesting.test.discovery.SecuredEndpoint;
import io.quarkiverse.mutationtesting.test.discovery.SecuredResource;
import io.quarkiverse.mutationtesting.test.discovery.ShortSku;
import io.quarkiverse.mutationtesting.test.discovery.Sku;
import io.quarkiverse.mutationtesting.test.discovery.Stock;
import io.quarkiverse.mutationtesting.test.discovery.TransactionalService;

class MutantDiscoveryTest {

    private static final String PACKAGE = "io.quarkiverse.mutationtesting.test.discovery.";

    private static Index index;

    private static Map<Mutant, Switchability> mutants;

    @BeforeAll
    static void indexTheClasses() throws IOException {
        index = Index.of(OrderService.class, SecuredResource.class,
                TransactionalService.class, TransactionalService.Plain.class, Constraints.class,
                Constraints.Declared.class, Constraints.Base.class, Constraints.Fields.class,
                OrderServiceTest.class, OrderServiceTest.Fixture.class);
        mutants = MutantDiscovery.mutants(index, MutantSelection.everything());
    }

    @Test
    void aKindOfAnnotationThatIsSwitchedOffIsNotMutated() {
        String cancel = "cancel:jakarta.annotation.security.RolesAllowed";
        String anyUser = "cancel:roles-allowed(authenticated)";
        String find = "find(java.lang.String):io.quarkus.security.Authenticated";
        String save = "save:jakarta.transaction.Transactional";
        String name = "save:jakarta.validation.constraints.NotBlank@0";
        String order = "save:jakarta.validation.Valid@1";

        assertThat(mutantsOfOrderService(false, true, true)).containsExactly(save, name, order);
        assertThat(mutantsOfOrderService(true, false, true)).containsExactly(cancel, anyUser, find, name, order);
        assertThat(mutantsOfOrderService(true, true, false)).containsExactly(cancel, anyUser, find, save);
    }

    private static List<String> mutantsOfOrderService(boolean security, boolean transaction, boolean validation) {
        String orderService = PACKAGE + "OrderService#";
        return MutantDiscovery
                .mutants(index, new MutantSelection(security, transaction, validation, List.of(), List.of())).keySet()
                .stream().map(Mutant::name).filter(name -> name.startsWith(orderService))
                .map(name -> name.substring(orderService.length())).toList();
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            "OrderService; ; OrderService",
            "io.quarkiverse.mutationtesting.test.discovery.OrderService; ; OrderService",
            "TransactionalService; ; TransactionalService, TransactionalService$Plain",
            "TransactionalService$Plain; ; TransactionalService$Plain",
            "OrderService, SecuredResource; ; OrderService, SecuredResource",
            "io.quarkiverse.mutationtesting.test.discovery.*; Constraints, TransactionalService; OrderService, SecuredResource",
            "io.quarkiverse.mutationtesting.**; io.quarkiverse.mutationtesting.test.discovery.*; ",
            "io.quarkiverse.mutationtesting.test.*; ; ",
            "io.quarkiverse.mutation.**; ; ",
            "; SecuredResource, Constraints$Base, Constraints$Fields; Constraints, Constraints$Declared, OrderService, "
                    + "TransactionalService, TransactionalService$Plain" })
    void theClassesToMutateAreChosenByNameOrByPackage(String include, String exclude, String mutated) {
        MutantSelection selection = new MutantSelection(true, true, true, elements(include), elements(exclude));

        assertThat(MutantDiscovery.mutants(index, selection).keySet().stream().map(Mutant::className).distinct()
                .map(name -> name.substring(PACKAGE.length())))
                .containsExactlyElementsOf(elements(mutated));
    }

    @Test
    void theSpacesAroundAClassPatternAreIgnored() {
        List<String> patterns = List.of("OrderService", " SecuredResource ");
        MutantSelection included = new MutantSelection(true, true, true, patterns, List.of());
        MutantSelection excluded = new MutantSelection(true, true, true, List.of(), patterns);

        assertThat(MutantDiscovery.mutants(index, included).keySet()).extracting(Mutant::className)
                .contains(PACKAGE + "OrderService", PACKAGE + "SecuredResource");
        assertThat(MutantDiscovery.mutants(index, excluded).keySet()).extracting(Mutant::className)
                .doesNotContain(PACKAGE + "OrderService", PACKAGE + "SecuredResource");
    }

    private static List<String> elements(String list) {
        return list == null ? List.of() : List.of(list.split(", "));
    }

    @Test
    void everyTargetAnnotationOfAMethodOrParameterIsOneMutant() {
        assertThat(mutants.keySet()).map(Mutant::name).filteredOn(name -> name.startsWith(PACKAGE + "OrderService#"))
                .containsExactly(
                        PACKAGE + "OrderService#cancel:jakarta.annotation.security.RolesAllowed",
                        PACKAGE + "OrderService#cancel:roles-allowed(authenticated)",
                        PACKAGE + "OrderService#find(java.lang.String):io.quarkus.security.Authenticated",
                        PACKAGE + "OrderService#save:jakarta.transaction.Transactional",
                        PACKAGE + "OrderService#save:jakarta.validation.constraints.NotBlank@0",
                        PACKAGE + "OrderService#save:jakarta.validation.Valid@1");
    }

    @Test
    void theAnnotationOfARecordComponentIsOneMutantAndNotOneForEachCopyOfTheCompiler() throws IOException {
        Map<Mutant, Switchability> found = MutantDiscovery.mutants(Index.of(Constraints.Component.class),
                MutantSelection.everything());

        assertThat(found.keySet()).map(Mutant::name).containsExactly(
                PACKAGE + "Constraints$Component#child:jakarta.validation.Valid@field",
                PACKAGE + "Constraints$Component#code:jakarta.validation.constraints.Size",
                PACKAGE + "Constraints$Component#code:jakarta.validation.constraints.Size@field",
                PACKAGE + "Constraints$Component#name:jakarta.validation.constraints.NotBlank@field");
    }

    @Test
    void anAnnotationOfATypeArgumentIsAMutantNamedWithTheTypeArgumentsThatLeadToIt() throws IOException {
        Map<Mutant, Switchability> found = MutantDiscovery.mutants(
                Index.of(Constraints.Elements.class, Constraints.Batch.class), MutantSelection.everything());

        assertThat(found.keySet()).map(Mutant::name).containsExactlyInAnyOrder(
                PACKAGE + "Constraints$Batch#names:jakarta.validation.constraints.NotBlank<0>@field",
                PACKAGE + "Constraints$Elements#accept:jakarta.validation.constraints.NotEmpty@0",
                PACKAGE + "Constraints$Elements#accept:jakarta.validation.constraints.NotBlank<0>@0",
                PACKAGE + "Constraints$Elements#accept:jakarta.validation.constraints.NotBlank<0>@1",
                PACKAGE + "Constraints$Elements#accept:jakarta.validation.Valid<1,0>@1",
                PACKAGE + "Constraints$Elements#labels:jakarta.validation.constraints.NotBlank<0>@field",
                PACKAGE + "Constraints$Elements#names:jakarta.validation.constraints.NotNull<0>");
        assertThat(found.values()).containsOnly(Switchability.SWITCHABLE);
    }

    @Test
    void rolesAllowedHasASecondMutantThatDropsTheRolesUnlessAnyUserIsAllowedAlready() throws IOException {
        Map<Mutant, Switchability> found = MutantDiscovery.mutants(Index.of(RoleChecks.class),
                MutantSelection.everything());

        assertThat(found.keySet()).map(Mutant::name).containsExactly(
                PACKAGE + "RoleChecks:jakarta.annotation.security.RolesAllowed",
                PACKAGE + "RoleChecks#forAnyUser:jakarta.annotation.security.RolesAllowed",
                PACKAGE + "RoleChecks#forSomeRoles:jakarta.annotation.security.RolesAllowed",
                PACKAGE + "RoleChecks#forSomeRoles:roles-allowed(authenticated)");
    }

    @Test
    void repeatedPermissionsAreOneMutantAndAnAuthorizationPolicyIsListedButNotSwitched() throws IOException {
        Map<Mutant, Switchability> found = MutantDiscovery.mutants(Index.of(PolicedResource.class),
                MutantSelection.everything());

        assertThat(found.entrySet()).extracting(entry -> entry.getKey().name(), Map.Entry::getValue).containsExactly(
                tuple(PACKAGE + "PolicedResource#open:io.quarkus.vertx.http.security.AuthorizationPolicy",
                        Switchability.NO_SWITCH_FOR_ANNOTATION),
                tuple(PACKAGE + "PolicedResource#readAndAudit:io.quarkus.security.PermissionsAllowed$List",
                        Switchability.SWITCHABLE));
    }

    @Test
    void theConstraintsThatHibernateValidatorFoundAreMutatedAndSwitchedUnlessTheyAreMadeOfOthers() throws IOException {
        String hibernate = "org.hibernate.validator.constraints.";
        KnownConstraints constraints = KnownConstraints.of(Set.of(DotName.createSimple(Sku.class),
                DotName.createSimple(ShortSku.class), DotName.createSimple(hibernate + "Length")),
                Index.of(Sku.class, ShortSku.class));

        Map<Mutant, Switchability> found = MutantDiscovery.mutants(Index.of(Stock.class), MutantSelection.everything(),
                constraints);

        assertThat(found.entrySet()).extracting(entry -> entry.getKey().name(), Map.Entry::getValue).containsExactly(
                tuple(PACKAGE + "Stock#add:" + PACKAGE + "Sku@0", Switchability.SWITCHABLE),
                tuple(PACKAGE + "Stock#add:" + PACKAGE + "ShortSku@1", Switchability.MADE_OF_OTHER_CONSTRAINTS),
                tuple(PACKAGE + "Stock#add:" + hibernate + "Length@2", Switchability.SWITCHABLE),
                tuple(PACKAGE + "Stock#unit:" + PACKAGE + "Sku@field", Switchability.SWITCHABLE));
        assertThat(MutantDiscovery.mutants(Index.of(Stock.class), MutantSelection.everything())).isEmpty();
    }

    @Test
    void theNameOfAMutantOfAnOverloadedMethodSwitchesThatOverloadOnly() throws IOException {
        String roles = ":jakarta.annotation.security.RolesAllowed";
        String anyUser = ":roles-allowed(authenticated)";
        String transactional = ":jakarta.transaction.Transactional";
        String notBlank = ":jakarta.validation.constraints.NotBlank@0";

        Map<Mutant, Switchability> found = MutantDiscovery.mutants(Index.of(Overloads.class), MutantSelection.everything());

        assertThat(found.values()).containsOnly(Switchability.SWITCHABLE);
        assertThat(found.keySet()).map(Mutant::name).containsExactly(
                PACKAGE + "Overloads#find(int,[Ljava.lang.String;)" + roles,
                PACKAGE + "Overloads#find(int,[Ljava.lang.String;)" + anyUser,
                PACKAGE + "Overloads#find(java.lang.String)" + roles,
                PACKAGE + "Overloads#find(java.lang.String)" + anyUser,
                PACKAGE + "Overloads#rename(java.lang.String)" + notBlank,
                PACKAGE + "Overloads#rename(java.lang.String,long)" + notBlank,
                PACKAGE + "Overloads#save(java.lang.Comparable)" + transactional,
                PACKAGE + "Overloads#save(java.util.Map$Entry)" + transactional);
        for (Mutant mutant : found.keySet()) {
            System.setProperty(ActiveMutant.PROPERTY, mutant.name());
            try {
                assertThat(Overloads.class.getDeclaredMethods())
                        .filteredOn(method -> ActiveMutant.annotationRemovedFrom(Overloads.class.getName(), method.getName(),
                                ActiveMutant.parameterTypesOf(method), mutant.parameterIndex()) != null)
                        .singleElement()
                        .extracting(method -> MethodType.methodType(method.getReturnType(), method.getParameterTypes())
                                .toMethodDescriptorString())
                        .isEqualTo(mutant.methodDescriptor());
            } finally {
                System.clearProperty(ActiveMutant.PROPERTY);
            }
        }
    }

    @Test
    void theBridgeOfAMethodWithATypeParameterIsNotAMutantAndNotAnOverload() throws IOException {
        Map<Mutant, Switchability> found = MutantDiscovery.mutants(
                Index.of(Overloads.Store.class, Overloads.Orders.class), MutantSelection.everything());

        assertThat(found.keySet()).map(Mutant::name).containsExactly(
                PACKAGE + "Overloads$Orders#put:jakarta.validation.constraints.NotNull@0",
                PACKAGE + "Overloads$Store#put:jakarta.validation.constraints.NotNull@0");
    }

    @Test
    void aTestClassAndTheClassesNestedInItAreNotMutated() {
        assertThat(mutants.keySet()).map(Mutant::className).noneMatch(name -> name.startsWith(PACKAGE + "OrderServiceTest"));
    }

    @ParameterizedTest
    @CsvSource({
            "OrderService#cancel:jakarta.annotation.security.RolesAllowed, SWITCHABLE",
            "OrderService#cancel:roles-allowed(authenticated), SWITCHABLE",
            "OrderService#save:jakarta.transaction.Transactional, SWITCHABLE",
            "OrderService#save:jakarta.validation.constraints.NotBlank@0, SWITCHABLE",
            "OrderService#save:jakarta.validation.Valid@1, SWITCHABLE",
            "Constraints#result:jakarta.validation.constraints.NotNull, SWITCHABLE",
            "TransactionalService$Plain#inNewTransaction:jakarta.transaction.Transactional, SWITCHABLE",
            "SecuredResource#write:jakarta.transaction.Transactional, SWITCHABLE",
            "TransactionalService#secured:jakarta.annotation.security.RolesAllowed, SWITCHABLE",
            "OrderService#find(java.lang.String):io.quarkus.security.Authenticated, SWITCHABLE",
            "SecuredResource#blocked:jakarta.annotation.security.DenyAll, SWITCHABLE",
            "TransactionalService#inNewTransaction:jakarta.transaction.Transactional, SWITCHABLE",
            "Constraints$Declared#accept:jakarta.validation.constraints.NotNull@0, SWITCHABLE",
            "Constraints$Base#accept:jakarta.validation.constraints.NotNull@0, SWITCHABLE",
            "TransactionalService$Plain#mandatory:jakarta.transaction.Transactional, SWITCHABLE",
            "TransactionalService$Plain#never:jakarta.transaction.Transactional, SWITCHABLE",
            "TransactionalService$Plain#later:jakarta.transaction.Transactional, SWITCHABLE",
            "TransactionalService$Plain#stage:jakarta.transaction.Transactional, SWITCHABLE",
            "Constraints#several:jakarta.validation.constraints.Size$List@0, NO_SWITCH_FOR_ANNOTATION",
            "SecuredResource:jakarta.annotation.security.RolesAllowed, SWITCHABLE",
            "SecuredResource:roles-allowed(authenticated), SWITCHABLE",
            "TransactionalService:jakarta.transaction.Transactional, SWITCHABLE",
            "Constraints$Fields#name:jakarta.validation.constraints.NotBlank@field, SWITCHABLE",
            "Constraints$Fields#child:jakarta.validation.Valid@field, SWITCHABLE",
            "Constraints$Fields#codes:jakarta.validation.constraints.Size$List@field, NO_SWITCH_FOR_ANNOTATION"
    })
    void aMutantIsSwitchedAtRunTimeOnlyWhenTheResultIsTheSame(String name, Switchability expected) {
        assertThat(mutants.entrySet()).filteredOn(entry -> entry.getKey().name().equals(PACKAGE + name)).singleElement()
                .extracting(Map.Entry::getValue).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "PermittedResource, SWITCHABLE",
            "PermittedResource$Multiple, SWITCHABLE",
            "PermittedResource$CheckedWithIdentityOnly, SWITCHABLE",
            "PermittedResource$WithParams, SAME_KIND_ON_CLASS",
            "PermittedResource$WithCustomPermission, SAME_KIND_ON_CLASS",
            "PermittedResource$CheckedWithArg, SAME_KIND_ON_CLASS"
    })
    void aClassWithPermissionsAllowedIsSwitchedUnlessItDependsOnTheMethod(String simpleClassName, Switchability expected)
            throws IOException {
        Index permissionsIndex = Index.of(PermittedResource.class, PermittedResource.Multiple.class,
                PermittedResource.WithParams.class, PermittedResource.WithCustomPermission.class,
                PermittedResource.CheckedWithArg.class, PermittedResource.CheckedWithIdentityOnly.class);
        Map<Mutant, Switchability> found = MutantDiscovery.mutants(permissionsIndex, MutantSelection.everything());

        assertThat(found.entrySet())
                .filteredOn(entry -> entry.getKey().className().equals(PACKAGE + simpleClassName)
                        && entry.getKey().parameterIndex() == ActiveMutant.ON_METHOD)
                .singleElement()
                .extracting(Map.Entry::getValue)
                .isEqualTo(expected);
    }

    @Test
    void aClassLevelPermissionsAllowedAnnotationItselfIsSwitchable() throws IOException {
        Map<Mutant, Switchability> found = MutantDiscovery.mutants(Index.of(PermittedResource.class),
                MutantSelection.everything());

        assertThat(found.entrySet())
                .filteredOn(entry -> entry.getKey().parameterIndex() == ActiveMutant.ON_CLASS)
                .singleElement()
                .extracting(Map.Entry::getValue)
                .isEqualTo(Switchability.SWITCHABLE);
    }

    @Test
    void theSecurityAnnotationOfAWebSocketEndpointIsSwitchedUnlessTheEndpointHasAnIdOfItsOwn() throws IOException {
        Map<Mutant, Switchability> found = MutantDiscovery.mutants(
                Index.of(SecuredEndpoint.class, SecuredEndpoint.WithAnId.class), MutantSelection.everything());

        assertThat(found.entrySet()).extracting(entry -> entry.getKey().name(), Map.Entry::getValue).containsExactly(
                tuple(PACKAGE + "SecuredEndpoint:io.quarkus.security.Authenticated", Switchability.SWITCHABLE),
                tuple(PACKAGE + "SecuredEndpoint$WithAnId:io.quarkus.security.Authenticated",
                        Switchability.CHECKED_ON_THE_UPGRADE));
    }
}
