/*
 * Copyright (C) 2017-2026 Dominic Heutelbeck (dominic@heutelbeck.com)
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.sapl.extensions.attributerepository;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.bind.AbstractBindHandler;
import org.springframework.boot.context.properties.bind.BindContext;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName.Form;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.IterableConfigurationPropertySource;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.ssl.NoSuchSslBundleException;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.core.env.Environment;
import org.springframework.util.PlaceholderResolutionException;

import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryRegistry;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.pdp.configuration.source.PdpIdValidator;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import static io.sapl.attributes.repository.AttributeRepositoryRegistry.VOLATILE;

/**
 * Builds the attribute repository registry of a PDP from the settings of its
 * application. The settings below a prefix hold the field {@code default},
 * the name of the instance of a PDP id whose configuration names none, and
 * the instances by name below {@code instances}. The instance
 * {@value AttributeRepositoryRegistry#VOLATILE} keeps its values in memory
 * and always exists. Every other instance is a
 * database of a type, found through the {@link AttributeRepositoryProvider}
 * of the type on the class path.
 * <p>
 * The settings are read strictly. A field nobody reads, a value of the wrong
 * type, an invalid name and every other invalid setting stop the build with a
 * message that names the instance and the field, but never a value of a
 * field. A database that cannot be reached does not stop the build: its
 * instance connects when it first needs the database.
 *
 * @since 4.2.0
 */
@Slf4j
@UtilityClass
public class AttributeRepositoryFactory {

    static final String ERROR_ALLOW_AND_DENY                     = "The attribute repository instance %s has both pdpIds.allow and pdpIds.deny, but may have only one of them.";
    static final String ERROR_BUILD_FAILED                       = "The attribute repository instance %s cannot be built. It failed with %s.";
    static final String ERROR_CAPACITY_NOT_POSITIVE              = "The capacity of the attribute repository instances must be at least one, but it is %d.";
    static final String ERROR_DEFAULT_NOT_ENABLED                = "The field default of the attribute repositories names %s, which is no enabled attribute repository instance.";
    static final String ERROR_DEFAULT_PLACEHOLDER_UNRESOLVED     = "The field default of the attribute repositories holds a placeholder that cannot be resolved.";
    static final String ERROR_INVALID_INSTANCE                   = "The attribute repository instance %s is invalid: %s";
    static final String ERROR_INVALID_NAME                       = "The name %s of an attribute repository instance must start with a lower case letter and hold only lower case letters and digits.";
    static final String ERROR_INVALID_PDP_ID                     = "The field pdpIds of the attribute repository instance %s holds an entry that is no PDP id. A PDP id has 1 to %d characters, each a letter, a digit, a dot, a hyphen or an underscore.";
    static final String ERROR_INVALID_VALUE                      = "The field %s of the attribute repository instance %s has a value of the wrong type.";
    static final String ERROR_MAX_VALUE_BYTES_OUT_OF_RANGE       = "The field maxValueBytes of the attribute repository instance %s must be from 1 to %d.";
    static final String ERROR_PLACEHOLDER_UNRESOLVED             = "The field %s of the attribute repository instance %s holds a placeholder that cannot be resolved.";
    static final String ERROR_SETTING_NOT_READ                   = "The setting %s is not read. The settings of the attribute repositories are below %s, and an environment variable for them starts with %s.";
    static final String ERROR_SSL_BUNDLE_WITH_INSECURE_TRANSPORT = "The attribute repository instance %s has an sslBundle and allows insecure transport, but a connection without TLS uses no SSL bundle.";
    static final String ERROR_TYPE_MISSING                       = "The attribute repository instance %s has no field type, and its name is no type. Available types: %s.";
    static final String ERROR_TYPE_OF_VOLATILE                   = "The built-in attribute repository instance volatile has no field type.";
    static final String ERROR_TYPE_VOLATILE                      = "The field type of the attribute repository instance %s must not be volatile, since the built-in instance volatile is the only one of this type.";
    static final String ERROR_UNKNOWN_FIELD                      = "The attribute repository instance %s has the unknown field %s.";
    static final String ERROR_UNKNOWN_SETTING                    = "The attribute repositories have the unknown setting %s.";
    static final String ERROR_UNKNOWN_SSL_BUNDLE                 = "The field sslBundle of the attribute repository instance %s names the SSL bundle %s, which does not exist.";
    static final String ERROR_UNKNOWN_TYPE                       = "The field type of the attribute repository instance %s names the type %s, which is not available. Available types: %s.";
    static final String WARN_INSECURE_TRANSPORT                  = "The attribute repository instance {} connects to its database without TLS, since it allows insecure transport. Its credentials and attribute values cross the network in clear text.";

    /**
     * The most bytes of the text of a value in memory, 256 MiB. No database
     * bounds it, so it is the bound of the largest database, Redis.
     */
    static final int MOST_VOLATILE_VALUE_BYTES = 256 * 1024 * 1024;

    private static final String  DEFAULT   = "default";
    private static final String  INSTANCES = "instances";
    private static final Pattern NAME      = Pattern.compile("[a-z][a-z0-9]*");

    private static final Map<String, AttributeRepositoryProvider> PROVIDERS = loadProviders();

    /**
     * Builds the registry with the enabled instances. A failure closes every
     * attribute repository built before it.
     *
     * @param environment the settings
     * @param prefix the prefix of the settings of the attribute repositories
     * @param sslBundles the SSL bundles an instance may name
     * @param capacity how many waiting transactions each instance accepts
     * @return the registry of the enabled instances, which owns and closes
     * their attribute repositories
     * @throws InvalidSettingsException if a setting is invalid. The message
     * names the instance and the field
     * @throws IllegalArgumentException if the capacity is less than one
     */
    public static AttributeRepositoryRegistry registry(Environment environment, String prefix, SslBundles sslBundles,
            int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException(ERROR_CAPACITY_NOT_POSITIVE.formatted(capacity));
        }
        val settings = new Settings(environment, ConfigurationPropertyName.of(prefix), sslBundles);
        settings.requireNoSettingBelowSplitPrefix();
        val defaultName = settings.defaultName();
        val definitions = new ArrayList<Definition>();
        try {
            for (val name : settings.instanceNames()) {
                definitions.add(settings.definition(name));
            }
        } catch (RuntimeException e) {
            definitions.forEach(Definition::closeStore);
            throw e;
        }
        if (definitions.stream()
                .noneMatch(definition -> definition.enabled() && definition.name().equals(defaultName))) {
            definitions.forEach(Definition::closeStore);
            throw new InvalidSettingsException(ERROR_DEFAULT_NOT_ENABLED.formatted(defaultName));
        }
        return build(definitions, defaultName, capacity);
    }

    /**
     * @param name a text
     * @return whether the text has the form of the name of an instance: a
     * lower case letter, then lower case letters and digits
     */
    public static boolean isInstanceName(String name) {
        return NAME.matcher(name).matches();
    }

    /**
     * @return {@value AttributeRepositoryRegistry#VOLATILE} and the types of
     * the providers on the class path
     */
    static Set<String> availableTypes() {
        val types = new TreeSet<>(PROVIDERS.keySet());
        types.add(VOLATILE);
        return types;
    }

    private static AttributeRepositoryRegistry build(List<Definition> definitions, String defaultName, int capacity) {
        // Without the built-in instance, since the instance volatile of the settings is
        // registered like every other one, with its largest value and its PDP ids.
        val registry = AttributeRepositoryRegistry.builder().noVolatile().defaultRepository(defaultName);
        val built    = new ArrayList<AttributeRepository>();
        val waiting  = new ArrayDeque<>(definitions);
        try {
            while (!waiting.isEmpty()) {
                val definition = waiting.element();
                if (definition.enabled()) {
                    val repository = repositoryOf(definition, capacity);
                    built.add(repository);
                    register(registry, definition, repository);
                } else {
                    definition.closeStore();
                }
                waiting.remove();
            }
            return registry.build();
        } catch (RuntimeException e) {
            built.forEach(AttributeRepository::close);
            waiting.forEach(Definition::closeStore);
            throw e;
        }
    }

    private static void register(AttributeRepositoryRegistry.Builder registry, Definition definition,
            AttributeRepository repository) {
        val name  = definition.name();
        val allow = definition.pdpIds().allow();
        val deny  = definition.pdpIds().deny();
        if (allow != null) {
            registry.registerAllowing(name, repository, allow);
        } else if (deny != null) {
            registry.registerDenying(name, repository, deny);
        } else {
            registry.register(name, repository);
        }
        if (definition.store() != null && definition.transport().isPlainText()) {
            log.warn(WARN_INSECURE_TRANSPORT, name);
        }
    }

    private static AttributeRepositoryProvider providerOf(String name, @Nullable String type) {
        if (VOLATILE.equals(type)) {
            throw new InvalidSettingsException(ERROR_TYPE_VOLATILE.formatted(name));
        }
        val provider = PROVIDERS.get(type == null ? name : type);
        if (provider != null) {
            return provider;
        }
        if (type == null) {
            throw new InvalidSettingsException(ERROR_TYPE_MISSING.formatted(name, availableTypes()));
        }
        throw new InvalidSettingsException(ERROR_UNKNOWN_TYPE.formatted(name, type, availableTypes()));
    }

    private static AttributeRepository repositoryOf(Definition definition, int capacity) {
        val store = definition.store();
        if (store == null) {
            return new InMemoryAttributeRepository(capacity, definition.maxValueBytes());
        }
        return new PersistentAttributeRepository(store, capacity, PersistentAttributeRepository.DEFAULT_POLL_INTERVAL,
                PersistentAttributeRepository.DEFAULT_FIRST_RETRY_DELAY,
                PersistentAttributeRepository.DEFAULT_MAX_RETRY_DELAY,
                PersistentAttributeRepository.DEFAULT_TRANSACTION_TIMEOUT, definition.maxValueBytes());
    }

    private static Map<String, AttributeRepositoryProvider> loadProviders() {
        val providers = new HashMap<String, AttributeRepositoryProvider>();
        for (val provider : ServiceLoader.load(AttributeRepositoryProvider.class)) {
            providers.putIfAbsent(provider.type(), provider);
        }
        return Map.copyOf(providers);
    }

    /**
     * An instance as its settings describe it, with the access to its database
     * for a database instance.
     */
    private record Definition(
            String name,
            boolean enabled,
            int maxValueBytes,
            PdpIds pdpIds,
            TransportSecurity transport,
            @Nullable RepositoryStore store) {

        void closeStore() {
            if (store != null) {
                store.close();
            }
        }
    }

    /** The fields every instance has. */
    record InstanceFields(
            @Nullable String type,
            @Nullable Boolean enabled,
            @Nullable Integer maxValueBytes,
            @Nullable PdpIds pdpIds) {}

    /** The fields of the connection of a database instance. */
    record TransportFields(@Nullable String sslBundle, @Nullable Boolean allowInsecureTransport) {}

    /** The settings of the attribute repositories below their prefix. */
    private static final class Settings {

        private final Iterable<ConfigurationPropertySource> sources;
        private final PlaceholdersResolver                  placeholders;
        private final ConfigurationPropertyName             prefix;
        private final SslBundles                            sslBundles;

        private Settings(Environment environment, ConfigurationPropertyName prefix, SslBundles sslBundles) {
            this.sources = ConfigurationPropertySources.get(environment);
            // A placeholder that cannot be resolved fails the binding instead of staying in the value.
            this.placeholders = value -> value instanceof String text ? environment.resolveRequiredPlaceholders(text)
                    : value;
            this.prefix       = prefix;
            this.sslBundles   = sslBundles;
        }

        /**
         * @throws InvalidSettingsException if a setting is below the prefix
         * written with a dot for each dash. An environment variable with an
         * underscore for a dash gives such a setting, and nothing reads it
         */
        void requireNoSettingBelowSplitPrefix() {
            val split = ConfigurationPropertyName.of(prefix.toString().replace('-', '.'));
            if (split.equals(prefix)) {
                return;
            }
            val notRead = new TreeSet<>(namesIn(sources, split::isAncestorOf));
            if (!notRead.isEmpty()) {
                val variables = prefix.toString().replace("-", "").replace('.', '_').toUpperCase(Locale.ROOT) + "_";
                throw new InvalidSettingsException(
                        ERROR_SETTING_NOT_READ.formatted(camelCase(notRead.first()), camelCase(prefix), variables));
            }
        }

        String defaultName() {
            val settings = new Binder(sources, placeholders, ApplicationConversionService.getSharedInstance());
            return bound(() -> settings.bind(prefix.append(DEFAULT), Bindable.of(String.class)).orElse(VOLATILE),
                    failure -> ERROR_DEFAULT_PLACEHOLDER_UNRESOLVED);
        }

        /**
         * @param binding reads settings
         * @param message the message for a failure of the binding
         * @param <T> what the binding reads
         * @return what the binding read
         * @throws InvalidSettingsException if the binding fails
         */
        private static <T> T bound(Supplier<T> binding, Function<BindException, String> message) {
            try {
                return binding.get();
            } catch (BindException e) {
                // The failure of a binding holds the value, which can be a credential.
                throw new InvalidSettingsException(message.apply(e));
            }
        }

        /**
         * The names of the instances, with {@value AttributeRepositoryRegistry#VOLATILE}.
         *
         * @throws InvalidSettingsException if a setting is neither the default
         * nor below the instances
         */
        Set<String> instanceNames() {
            val depth = prefix.getNumberOfElements();
            val names = new TreeSet<String>();
            names.add(VOLATILE);
            for (val name : namesIn(sources, prefix::isAncestorOf)) {
                val setting = name.getElement(depth, Form.UNIFORM);
                val nested  = name.getNumberOfElements() > depth + 1;
                if (nested && INSTANCES.equals(setting)) {
                    names.add(name.getElement(depth + 1, Form.ORIGINAL));
                } else if (nested || !isDefaultOrEmptyInstances(setting, name)) {
                    throw new InvalidSettingsException(ERROR_UNKNOWN_SETTING.formatted(camelCase(name.subName(depth))));
                }
            }
            return names;
        }

        /** Whether a setting right below the prefix is the default, or the instances without any instance. */
        private boolean isDefaultOrEmptyInstances(String setting, ConfigurationPropertyName name) {
            return DEFAULT.equals(setting) || INSTANCES.equals(setting) && isLeftEmpty(name);
        }

        /** Whether a setting has no value in any source, as a key without content in a file has. */
        private boolean isLeftEmpty(ConfigurationPropertyName name) {
            for (val source : sources) {
                val property = source.getConfigurationProperty(name);
                if (property != null && !"".equals(property.getValue())) {
                    return false;
                }
            }
            return true;
        }

        Definition definition(String name) {
            if (!isInstanceName(name)) {
                throw new InvalidSettingsException(ERROR_INVALID_NAME.formatted(name));
            }
            val instancePrefix = prefix.append(INSTANCES).append(name);
            val scoped         = new ArrayList<ConfigurationPropertySource>();
            sources.forEach(source -> scoped.add(source.withPrefix(instancePrefix.toString())));
            val bound    = new BoundNames();
            val settings = new Binder(scoped, placeholders, ApplicationConversionService.getSharedInstance(), null,
                    bound);
            return bound(() -> definition(name, settings, new Fields(instancePrefix, bound)),
                    failure -> messageOf(failure).formatted(camelCase(failure.getName()), name));
        }

        private static String messageOf(BindException failure) {
            if (failure.getCause() instanceof PlaceholderResolutionException) {
                return ERROR_PLACEHOLDER_UNRESOLVED;
            }
            return ERROR_INVALID_VALUE;
        }

        private Definition definition(String name, Binder settings, Fields fieldsRead) {
            val fields  = ProviderFields.bind(settings, InstanceFields.class);
            val enabled = !Boolean.FALSE.equals(fields.enabled());
            val pdpIds  = pdpIdsOf(name, fields.pdpIds());
            if (VOLATILE.equals(name)) {
                if (fields.type() != null) {
                    throw new InvalidSettingsException(ERROR_TYPE_OF_VOLATILE);
                }
                requireKnownFields(name, fieldsRead);
                return new Definition(name, enabled,
                        maxValueBytesOf(name, fields.maxValueBytes(), MOST_VOLATILE_VALUE_BYTES), pdpIds,
                        TransportSecurity.plainText(), null);
            }
            val provider      = providerOf(name, fields.type());
            val maxValueBytes = maxValueBytesOf(name, fields.maxValueBytes(), provider.mostValueBytes());
            val transport     = transportOf(name, ProviderFields.bind(settings, TransportFields.class));
            val store         = storeOf(name, provider, settings, transport);
            try {
                requireKnownFields(name, fieldsRead);
            } catch (RuntimeException e) {
                store.close();
                throw e;
            }
            return new Definition(name, enabled, maxValueBytes, pdpIds, transport, store);
        }

        private TransportSecurity transportOf(String name, TransportFields fields) {
            val sslBundle = fields.sslBundle();
            if (Boolean.TRUE.equals(fields.allowInsecureTransport())) {
                if (sslBundle != null) {
                    throw new InvalidSettingsException(ERROR_SSL_BUNDLE_WITH_INSECURE_TRANSPORT.formatted(name));
                }
                return TransportSecurity.plainText();
            }
            if (sslBundle == null) {
                return TransportSecurity.tls(SslBundle.systemDefault());
            }
            try {
                return TransportSecurity.tls(sslBundles.getBundle(sslBundle));
            } catch (NoSuchSslBundleException e) {
                throw new InvalidSettingsException(ERROR_UNKNOWN_SSL_BUNDLE.formatted(name, sslBundle), e);
            }
        }

        /**
         * The access to the database of an instance. Of a failure other than
         * invalid settings only the kind is told, since the message of a driver
         * may contain a credential.
         */
        private static RepositoryStore storeOf(String name, AttributeRepositoryProvider provider, Binder settings,
                TransportSecurity transport) {
            try {
                transport.requireSupportedOptions();
                return provider.createStore(settings, transport);
            } catch (InvalidSettingsException e) {
                throw new InvalidSettingsException(ERROR_INVALID_INSTANCE.formatted(name, e.getMessage()), e);
            } catch (BindException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new InvalidSettingsException(ERROR_BUILD_FAILED.formatted(name, e.getClass().getName()));
            }
        }

        private static int maxValueBytesOf(String name, @Nullable Integer maxValueBytes, int mostValueBytes) {
            if (maxValueBytes == null) {
                return Math.min(AttributeRepository.DEFAULT_MAX_VALUE_BYTES, mostValueBytes);
            }
            if (maxValueBytes < 1 || maxValueBytes > mostValueBytes) {
                throw new InvalidSettingsException(ERROR_MAX_VALUE_BYTES_OUT_OF_RANGE.formatted(name, mostValueBytes));
            }
            return maxValueBytes;
        }

        private static PdpIds pdpIdsOf(String name, @Nullable PdpIds pdpIds) {
            if (pdpIds == null) {
                return new PdpIds(null, null);
            }
            if (pdpIds.allow() != null && pdpIds.deny() != null) {
                throw new InvalidSettingsException(ERROR_ALLOW_AND_DENY.formatted(name));
            }
            val named = pdpIds.allow() == null ? pdpIds.deny() : pdpIds.allow();
            if (named != null && !named.stream().allMatch(PdpIdValidator::isValidPdpId)) {
                throw new InvalidSettingsException(
                        ERROR_INVALID_PDP_ID.formatted(name, PdpIdValidator.MAX_PDP_ID_LENGTH));
            }
            return pdpIds;
        }

        /**
         * @throws InvalidSettingsException if a setting of the instance was not
         * bound, naming the first one
         */
        private void requireKnownFields(String name, Fields fieldsRead) {
            val depth   = fieldsRead.instancePrefix().getNumberOfElements();
            val unknown = new TreeSet<ConfigurationPropertyName>();
            for (val setting : namesIn(sources, fieldsRead.instancePrefix()::isAncestorOf)) {
                val field = setting.subName(depth);
                if (!fieldsRead.bound().names.contains(field)) {
                    unknown.add(field);
                }
            }
            if (!unknown.isEmpty()) {
                throw new InvalidSettingsException(ERROR_UNKNOWN_FIELD.formatted(name, camelCase(unknown.first())));
            }
        }

        /**
         * The name of a setting in camelCase, the spelling of the documentation,
         * since the text of a name gives each of its elements in lower case.
         * An element written in camelCase keeps its spelling, and an element
         * written in kebab-case is given in camelCase.
         */
        private static String camelCase(ConfigurationPropertyName name) {
            val text = new StringBuilder();
            for (var i = 0; i < name.getNumberOfElements(); i++) {
                val element = name.getElement(i, Form.ORIGINAL);
                if (name.chop(i + 1).isLastElementIndexed()) {
                    text.append('[').append(element).append(']');
                } else {
                    if (i > 0) {
                        text.append('.');
                    }
                    text.append(camelCase(element));
                }
            }
            return text.toString();
        }

        private static String camelCase(String element) {
            val text      = new StringBuilder();
            var upperCase = false;
            for (val character : element.toCharArray()) {
                if (character == '-') {
                    upperCase = true;
                } else {
                    text.append(upperCase ? Character.toUpperCase(character) : character);
                    upperCase = false;
                }
            }
            return text.toString();
        }

        private static Set<ConfigurationPropertyName> namesIn(Iterable<ConfigurationPropertySource> sources,
                Predicate<ConfigurationPropertyName> selected) {
            val names = new HashSet<ConfigurationPropertyName>();
            for (val source : sources) {
                if (source instanceof IterableConfigurationPropertySource iterable) {
                    iterable.stream().filter(selected).forEach(names::add);
                }
            }
            return names;
        }
    }

    /**
     * The settings of an instance and the fields its bindings read, named
     * relative to the instance.
     */
    private record Fields(ConfigurationPropertyName instancePrefix, BoundNames bound) {}

    /** Remembers every setting a binding read. */
    private static final class BoundNames extends AbstractBindHandler {

        private final Set<ConfigurationPropertyName> names = new HashSet<>();

        @Override
        public @Nullable Object onSuccess(ConfigurationPropertyName name, Bindable<?> target, BindContext context,
                Object result) {
            names.add(name);
            return super.onSuccess(name, target, context, result);
        }
    }
}
