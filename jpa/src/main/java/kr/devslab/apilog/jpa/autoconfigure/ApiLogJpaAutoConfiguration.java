package kr.devslab.apilog.jpa.autoconfigure;

import kr.devslab.apilog.autoconfigure.ApiLogCoreAutoConfiguration;
import kr.devslab.apilog.jpa.model.ApiLogEntity;
import kr.devslab.apilog.jpa.repository.ApiLogRepository;
import kr.devslab.apilog.jpa.writer.JpaApiLogWriter;
import kr.devslab.apilog.spi.ApiLogColumnLimits;
import kr.devslab.apilog.spi.ApiLogWriter;
import kr.devslab.apilog.spi.PayloadJsonMapper;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactoryBean;
import org.springframework.data.querydsl.EntityPathResolver;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;

import javax.sql.DataSource;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * JPA backend auto-configuration. Loads when JPA is on the classpath
 * ({@link jakarta.persistence.Entity}) and registers:
 *
 * <ul>
 *   <li>{@link JpaApiLogWriter} — the {@link ApiLogWriter} implementation that
 *       the core listener routes events through.</li>
 *   <li>{@link ApiLogRepository} — the Spring Data repository for
 *       {@link ApiLogEntity}.</li>
 *   <li>{@link ApiLogJpaSchemaInitializer} — runs {@code V1.0__create_api_log.sql}
 *       when {@code api.log.schema.management=builtin} (default).</li>
 * </ul>
 *
 * <p><b>No {@code @EntityScan}, no {@code @EnableJpaRepositories}.</b> Earlier
 * versions put both annotations on this class. Each of them silently switched
 * off the matching Spring Boot default for the whole application:
 * <ul>
 *   <li>{@code @EntityScan} fills {@code EntityScanPackages}, and Spring Boot
 *       only scans the application's own packages for entities while that
 *       list is empty — so the application's entities were no longer found
 *       unless it declared its own {@code @EntityScan};</li>
 *   <li>{@code @EnableJpaRepositories} registers the beans that make
 *       {@code JpaRepositoriesAutoConfiguration} back off — so the
 *       application's repositories were no longer created unless it declared
 *       its own {@code @EnableJpaRepositories}.</li>
 * </ul>
 * This class now adds exactly its own entity and its own repository and
 * leaves the application's scanning untouched: the entity is appended to
 * whatever {@link PersistenceManagedTypes} the application ends up with, and
 * the repository is built as a plain bean.
 *
 * <p>{@code ApiLogFlywayConfig} is {@code @Imported} so it gets picked up too
 * — its own {@code @ConditionalOnClass} + {@code @ConditionalOnProperty}
 * gates keep it dormant unless Flyway is on the classpath AND the consumer
 * opted in via {@code api.log.schema.management=flyway}.
 */
@AutoConfiguration(after = {
        ApiLogCoreAutoConfiguration.class,
        HibernateJpaAutoConfiguration.class,
        JpaRepositoriesAutoConfiguration.class})
@ConditionalOnClass(jakarta.persistence.Entity.class)
@ConditionalOnProperty(name = "api.log.enabled", havingValue = "true", matchIfMissing = true)
@Import(ApiLogFlywayConfig.class)
public class ApiLogJpaAutoConfiguration {

    /**
     * Adds {@link ApiLogEntity} to the persistence unit's managed types.
     *
     * <p>Works on the finished {@link PersistenceManagedTypes} bean — Spring
     * Boot's (built from the application's {@code @EntityScan} or, without
     * one, from its auto-configuration packages) or one the application
     * declared itself — so the application's own choice of packages is kept
     * and the api-log entity is added on top of it.
     *
     * <p><b>Several persistence units.</b> An application that declares one
     * {@link PersistenceManagedTypes} bean per persistence unit gets the
     * entity in one of them only, because only one of its databases has the
     * {@code api_log} table: the {@code @Primary} bean, or without a primary
     * one the bean named {@code persistenceManagedTypes} (Spring Boot's
     * name). If neither exists there is nothing to choose by and every bean
     * receives the entity. The repository itself is built on the
     * {@code entityManagerFactory} bean, see {@link #apiLogRepository}; the
     * unit chosen here has to be that factory's.
     *
     * <p>{@code static} because a {@link BeanPostProcessor} has to be
     * registered before the configuration class instance exists.
     */
    @Bean
    public static BeanPostProcessor apiLogEntityRegistrar() {
        return new ApiLogEntityRegistrar();
    }

    /**
     * The repository for {@link ApiLogEntity}, built directly with Spring
     * Data's factory instead of through {@code @EnableJpaRepositories}.
     *
     * <p>The bean's type is {@link ApiLogRepository}, not
     * {@link JpaRepositoryFactoryBean}, so Spring Boot's
     * {@code @ConditionalOnMissingBean(JpaRepositoryFactoryBean.class)} keeps
     * matching and the application's repositories are still auto-configured.
     * The factory bean is the same class {@code @EnableJpaRepositories} would
     * have used, so the repository behaves the same: derived queries,
     * transactional CRUD methods on the {@code transactionManager} bean, and
     * persistence exception translation.
     *
     * <p>Backs off when a bean of this type or name is already defined. That
     * is the case when the application's own repository scanning covers
     * {@code kr.devslab.apilog.jpa.repository} — for example an explicit
     * {@code @EnableJpaRepositories} that lists the api-log package, which
     * earlier versions required as a workaround. This class is ordered after
     * {@code JpaRepositoriesAutoConfiguration} so that Spring Boot's own scan
     * is seen as well.
     *
     * <p>The parameter is named {@code entityManagerFactory} on purpose: with
     * several {@link EntityManagerFactory} beans Spring falls back to the
     * parameter name, which selects the same bean
     * {@code @EnableJpaRepositories} used by default.
     */
    @Bean
    @ConditionalOnMissingBean(value = ApiLogRepository.class, name = "apiLogRepository")
    public ApiLogRepository apiLogRepository(EntityManagerFactory entityManagerFactory,
                                             BeanFactory beanFactory,
                                             ApplicationEventPublisher eventPublisher,
                                             ObjectProvider<EntityPathResolver> entityPathResolver) {
        JpaRepositoryFactoryBean<ApiLogRepository, ApiLogEntity, Long> factoryBean =
                new JpaRepositoryFactoryBean<>(ApiLogRepository.class);
        factoryBean.setEntityManager(SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory));
        factoryBean.setEntityPathResolver(entityPathResolver);
        factoryBean.setBeanClassLoader(ApiLogRepository.class.getClassLoader());
        factoryBean.setBeanFactory(beanFactory);
        factoryBean.setApplicationEventPublisher(eventPublisher);
        factoryBean.afterPropertiesSet();
        return factoryBean.getObject();
    }

    /**
     * Wire the JPA writer as the {@link ApiLogWriter} implementation. Spring
     * DI resolves {@link ApiLogRepository} (declared above) and
     * {@link PayloadJsonMapper} (from {@code ApiLogCoreAutoConfiguration})
     * lazily — no {@code @ConditionalOnBean} guards needed here, and removing
     * them avoids the "same-class @Bean evaluated before its own siblings are
     * registered" pitfall that bit v0.6.0's first CI run.
     */
    @Bean
    @ConditionalOnMissingBean(ApiLogWriter.class)
    public JpaApiLogWriter jpaApiLogWriter(ApiLogRepository repository, PayloadJsonMapper jsonMapper,
                                           ApiLogColumnLimits limits) {
        return new JpaApiLogWriter(repository, jsonMapper, limits);
    }

    /**
     * Creates the {@code api_log} table at startup when the consumer hasn't
     * picked a different management strategy (the default — BUILTIN). The
     * CREATE TABLE statements use IF NOT EXISTS, so this is idempotent and
     * safe to re-run on every boot.
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(
            prefix = "api.log.schema",
            name = "management",
            havingValue = "builtin",
            matchIfMissing = true
    )
    public ApiLogJpaSchemaInitializer apiLogJpaSchemaInitializer(DataSource dataSource) {
        return new ApiLogJpaSchemaInitializer(dataSource);
    }

    /**
     * Appends {@link ApiLogEntity} to the {@link PersistenceManagedTypes} bean
     * of the persistence unit that owns {@code api_log}, unless the bean lists
     * it already. Package-private: an implementation detail of this
     * auto-configuration.
     */
    static final class ApiLogEntityRegistrar implements BeanPostProcessor, BeanFactoryAware {

        private static final String ENTITY_CLASS_NAME = ApiLogEntity.class.getName();

        /** The name Spring Boot gives its own {@link PersistenceManagedTypes} bean. */
        private static final String DEFAULT_BEAN_NAME = "persistenceManagedTypes";

        private BeanFactory beanFactory;

        @Override
        public void setBeanFactory(BeanFactory beanFactory) {
            this.beanFactory = beanFactory;
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (!(bean instanceof PersistenceManagedTypes managedTypes)
                    || managedTypes.getManagedClassNames().contains(ENTITY_CLASS_NAME)
                    || !ownsApiLog(beanName)) {
                return bean;
            }
            List<String> classNames = new ArrayList<>(managedTypes.getManagedClassNames());
            classNames.add(ENTITY_CLASS_NAME);
            return new WithApiLogEntity(managedTypes, List.copyOf(classNames));
        }

        /**
         * Whether the {@link PersistenceManagedTypes} bean {@code beanName} is
         * the one to extend. With a single bean it always is. With several:
         * the primary one; without a primary one, the one with Spring Boot's
         * default name; with neither, all of them.
         */
        private boolean ownsApiLog(String beanName) {
            if (!(beanFactory instanceof ConfigurableListableBeanFactory factory)) {
                return true;
            }
            // allowEagerInit = false: only look at definitions, never create a
            // bean from inside a post-processor.
            String[] candidates = factory.getBeanNamesForType(PersistenceManagedTypes.class, true, false);
            if (candidates.length <= 1) {
                return true;
            }
            List<String> primaries = Arrays.stream(candidates)
                    .filter(name -> factory.containsBeanDefinition(name)
                            && factory.getBeanDefinition(name).isPrimary())
                    .toList();
            if (!primaries.isEmpty()) {
                return primaries.contains(beanName);
            }
            if (Arrays.asList(candidates).contains(DEFAULT_BEAN_NAME)) {
                return DEFAULT_BEAN_NAME.equals(beanName);
            }
            return true;
        }
    }

    /** The application's managed types plus {@link ApiLogEntity}; everything else is delegated. */
    private record WithApiLogEntity(PersistenceManagedTypes delegate, List<String> classNames)
            implements PersistenceManagedTypes {

        @Override
        public List<String> getManagedClassNames() {
            return classNames;
        }

        @Override
        public List<String> getManagedPackages() {
            return delegate.getManagedPackages();
        }

        @Override
        public URL getPersistenceUnitRootUrl() {
            return delegate.getPersistenceUnitRootUrl();
        }
    }
}
