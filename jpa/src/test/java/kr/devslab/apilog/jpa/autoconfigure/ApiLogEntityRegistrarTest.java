package kr.devslab.apilog.jpa.autoconfigure;

import kr.devslab.apilog.jpa.model.ApiLogEntity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which {@link PersistenceManagedTypes} bean receives {@link ApiLogEntity}.
 *
 * <p>An application with one persistence unit has one such bean and the
 * entity goes there. An application that declares one bean per persistence
 * unit must not get {@code api_log} mapped into every unit: only one of its
 * databases has the table, and {@code ddl-auto=validate} fails on the others.
 *
 * <p>No database and no {@code EntityManagerFactory} are needed: the beans are
 * registered by hand and only the registrar's choice is checked. Beans are
 * registered programmatically (no {@code @Configuration} class) so that the
 * component scan of this module's {@code @SpringBootTest} classes cannot pick
 * anything up from here.
 */
class ApiLogEntityRegistrarTest {

    private static final String API_LOG_ENTITY = ApiLogEntity.class.getName();

    @Test
    void theOnlyManagedTypesBeanReceivesTheEntity_whateverItsName() {
        try (AnnotationConfigApplicationContext context = contextWith(
                new Unit("ordersManagedTypes", false, "com.example.Order"))) {

            assertThat(managedClassNames(context, "ordersManagedTypes"))
                    .containsExactly("com.example.Order", API_LOG_ENTITY);
        }
    }

    @Test
    void withSeveralBeans_onlyThePrimaryOneReceivesTheEntity() {
        try (AnnotationConfigApplicationContext context = contextWith(
                new Unit("ordersManagedTypes", true, "com.example.Order"),
                new Unit("billingManagedTypes", false, "com.example.Invoice"))) {

            assertThat(managedClassNames(context, "ordersManagedTypes"))
                    .containsExactly("com.example.Order", API_LOG_ENTITY);
            assertThat(managedClassNames(context, "billingManagedTypes"))
                    .containsExactly("com.example.Invoice");
        }
    }

    @Test
    void withSeveralBeansAndNoPrimary_theOneWithSpringBootsDefaultNameReceivesTheEntity() {
        try (AnnotationConfigApplicationContext context = contextWith(
                new Unit("billingManagedTypes", false, "com.example.Invoice"),
                new Unit("persistenceManagedTypes", false, "com.example.Order"))) {

            assertThat(managedClassNames(context, "persistenceManagedTypes"))
                    .containsExactly("com.example.Order", API_LOG_ENTITY);
            assertThat(managedClassNames(context, "billingManagedTypes"))
                    .containsExactly("com.example.Invoice");
        }
    }

    @Test
    void withSeveralBeansAndNothingToChooseBy_everyBeanReceivesTheEntity() {
        // No primary bean and none with the default name: there is no way to
        // tell which unit owns api_log, and adding the entity nowhere would
        // leave the repository without a managed type.
        try (AnnotationConfigApplicationContext context = contextWith(
                new Unit("ordersManagedTypes", false, "com.example.Order"),
                new Unit("billingManagedTypes", false, "com.example.Invoice"))) {

            assertThat(managedClassNames(context, "ordersManagedTypes")).contains(API_LOG_ENTITY);
            assertThat(managedClassNames(context, "billingManagedTypes")).contains(API_LOG_ENTITY);
        }
    }

    @Test
    void aBeanThatAlreadyListsTheEntityIsLeftAsItIs() {
        try (AnnotationConfigApplicationContext context = contextWith(
                new Unit("persistenceManagedTypes", false, "com.example.Order", API_LOG_ENTITY))) {

            assertThat(managedClassNames(context, "persistenceManagedTypes"))
                    .containsExactly("com.example.Order", API_LOG_ENTITY);
        }
    }

    // ------------------------------------------------------------------ //
    // Fixtures                                                             //
    // ------------------------------------------------------------------ //

    private record Unit(String beanName, boolean primary, String... classNames) {}

    private static AnnotationConfigApplicationContext contextWith(Unit... units) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.registerBean("apiLogEntityRegistrar", BeanPostProcessor.class,
                ApiLogJpaAutoConfiguration::apiLogEntityRegistrar);
        for (Unit unit : units) {
            context.registerBean(unit.beanName(), PersistenceManagedTypes.class,
                    () -> PersistenceManagedTypes.of(unit.classNames()),
                    definition -> definition.setPrimary(unit.primary()));
        }
        context.refresh();
        return context;
    }

    private static java.util.List<String> managedClassNames(AnnotationConfigApplicationContext context, String beanName) {
        return context.getBean(beanName, PersistenceManagedTypes.class).getManagedClassNames();
    }
}
