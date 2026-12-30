package de.thkoeln.gm.keycloak.campus;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import org.jboss.logging.Logger;
import org.keycloak.broker.provider.AbstractIdentityProviderMapper;
import org.keycloak.broker.provider.BrokeredIdentityContext;
import org.keycloak.broker.saml.SAMLEndpoint;
import org.keycloak.broker.saml.SAMLIdentityProviderFactory;
import org.keycloak.dom.saml.v2.assertion.AssertionType;
import org.keycloak.dom.saml.v2.assertion.AttributeStatementType;
import org.keycloak.models.IdentityProviderMapperModel;
import org.keycloak.models.IdentityProviderSyncMode;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.cache.CachedUserModel;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.storage.StorageId;

public final class CampusAffiliationMapper extends AbstractIdentityProviderMapper {

  public static final String PROVIDER_ID = "campus-affiliation-idp-mapper";
  public static final String SOURCE_ATTRIBUTE = "source.attribute";
  public static final String RAW_USER_ATTRIBUTE = "raw.user.attribute";
  public static final String DERIVED_ATTRIBUTE_PREFIX = "derived.attribute.prefix";
  public static final String ROLE_PREFIX = "role.prefix";
  public static final String STUDY_PROGRAM_PATTERNS = "study.program.patterns";

  public static final String DEFAULT_SOURCE_ATTRIBUTE = "edupersonsopedtest";
  public static final String DEFAULT_RAW_USER_ATTRIBUTE = "campus-affiliation";
  public static final String DEFAULT_ATTRIBUTE_PREFIX = "campus-";
  public static final String DEFAULT_ROLE_PREFIX = "campus-";

  private static final Logger LOG = Logger.getLogger(CampusAffiliationMapper.class);
  private static final String[] COMPATIBLE_PROVIDERS = {SAMLIdentityProviderFactory.PROVIDER_ID};
  private static final List<ProviderConfigProperty> CONFIG_PROPERTIES = createConfigProperties();

  /** Far more than there are mappers; only stops ids of deleted mappers from piling up. */
  private static final int MAX_CACHED_CONFIGURATIONS = 256;

  private final Map<String, MapperConfiguration> configurations = new ConcurrentHashMap<>();

  @Override
  public String getId() {
    return PROVIDER_ID;
  }

  @Override
  public String[] getCompatibleProviders() {
    return COMPATIBLE_PROVIDERS;
  }

  @Override
  public String getDisplayCategory() {
    return "Attribute and role importer";
  }

  @Override
  public String getDisplayType() {
    return "Campus affiliation mapper";
  }

  @Override
  public String getHelpText() {
    return "Imports CampusID affiliations, derives study metadata and synchronizes campus realm"
        + " roles.";
  }

  @Override
  public List<ProviderConfigProperty> getConfigProperties() {
    return CONFIG_PROPERTIES;
  }

  @Override
  public boolean supportsSyncMode(IdentityProviderSyncMode syncMode) {
    return true;
  }

  @Override
  public void preprocessFederatedIdentity(
      KeycloakSession session,
      RealmModel realm,
      IdentityProviderMapperModel mapperModel,
      BrokeredIdentityContext context) {
    MapperConfiguration configuration = configuration(mapperModel);
    CampusAffiliationData data = parseContext(session, context, configuration);
    writeContextAttributes(context, configuration, data);
  }

  @Override
  public void importNewUser(
      KeycloakSession session,
      RealmModel realm,
      UserModel user,
      IdentityProviderMapperModel mapperModel,
      BrokeredIdentityContext context) {
    synchronizeUser(session, realm, user, mapperModel, context);
  }

  @Override
  public void updateBrokeredUser(
      KeycloakSession session,
      RealmModel realm,
      UserModel user,
      IdentityProviderMapperModel mapperModel,
      BrokeredIdentityContext context) {
    synchronizeUser(session, realm, user, mapperModel, context);
  }

  private void synchronizeUser(
      KeycloakSession session,
      RealmModel realm,
      UserModel user,
      IdentityProviderMapperModel mapperModel,
      BrokeredIdentityContext context) {
    MapperConfiguration configuration = configuration(mapperModel);
    CampusAffiliationData data = parseContext(session, context, configuration);
    writeUserAttributes(user, configuration, data);
    synchronizeRoles(realm, user, context, configuration, data);
  }

  /** Keycloak keeps one mapper object per server, so all realms and logins share this cache. */
  private MapperConfiguration configuration(IdentityProviderMapperModel mapperModel) {
    String id = Objects.requireNonNullElse(mapperModel.getId(), "");
    Map<String, String> config = mapperModel.getConfig();
    MapperConfiguration cached = configurations.get(id);
    if (cached != null && cached.isFor(config)) {
      return cached;
    }

    MapperConfiguration configuration = new MapperConfiguration(id, config);
    if (cached == null && configurations.size() >= MAX_CACHED_CONFIGURATIONS) {
      configurations.clear();
    }
    configurations.put(id, configuration);
    return configuration;
  }

  /**
   * Keycloak calls the mapper twice in the request of a returning user. The result is handed over
   * in the session, which ends with the request, and not in the context data, which Keycloak
   * serializes into the authentication session.
   */
  private static CampusAffiliationData parseContext(
      KeycloakSession session, BrokeredIdentityContext context, MapperConfiguration configuration) {
    String sessionKey = configuration.parsedAffiliationsKey;
    List<String> values = findAttributeValues(context, configuration.sourceAttribute);
    if (session.getAttribute(sessionKey) instanceof ParsedAffiliations parsed
        && parsed.configuration() == configuration
        && parsed.values().equals(values)) {
      return parsed.data();
    }

    CampusAffiliationData data =
        CampusAffiliationParser.parse(values, configuration.studyProgramPatterns);
    session.setAttribute(sessionKey, new ParsedAffiliations(configuration, values, data));
    return data;
  }

  private static List<String> findAttributeValues(
      BrokeredIdentityContext context, String sourceAttribute) {
    Object assertionValue = context.getContextData().get(SAMLEndpoint.SAML_ASSERTION);
    if (!(assertionValue instanceof AssertionType assertion)) {
      LOG.warn("No SAML assertion found in brokered identity context");
      return List.of();
    }

    Set<AttributeStatementType> statements = assertion.getAttributeStatements();
    if (statements == null) {
      return List.of();
    }

    List<String> values = new ArrayList<>();
    for (AttributeStatementType statement : statements) {
      for (AttributeStatementType.ASTChoiceType choice : statement.getAttributes()) {
        var attribute = choice.getAttribute();
        if (attribute == null
            || (!sourceAttribute.equals(attribute.getName())
                && !sourceAttribute.equals(attribute.getFriendlyName()))) {
          continue;
        }
        for (Object value : attribute.getAttributeValue()) {
          if (value != null) {
            values.add(value.toString());
          }
        }
      }
    }
    return values;
  }

  private static void writeContextAttributes(
      BrokeredIdentityContext context,
      MapperConfiguration configuration,
      CampusAffiliationData data) {
    writeAttributes(
        configuration,
        data,
        (name, values) -> {
          if (values.isEmpty()) {
            context.removeUserAttribute(name);
          } else {
            context.setUserAttribute(name, new ArrayList<>(values));
          }
        });
  }

  private static void writeUserAttributes(
      UserModel user, MapperConfiguration configuration, CampusAffiliationData data) {
    writeAttributes(
        configuration,
        data,
        (name, values) -> {
          if (values.isEmpty()) {
            user.removeAttribute(name);
          } else if (!isUnchanged(user, name, values)) {
            user.setAttribute(name, values);
          }
        });
  }

  /**
   * Keycloak compares as well, but copies and sorts both lists to do so. It also converts emails
   * and usernames to lower case, so these are always left to Keycloak.
   */
  private static boolean isUnchanged(UserModel user, String name, List<String> values) {
    return isCached(user)
        && !UserModel.EMAIL.equals(name)
        && !UserModel.USERNAME.equals(name)
        && values.equals(user.getAttributes().get(name));
  }

  private static void writeAttributes(
      MapperConfiguration configuration,
      CampusAffiliationData data,
      BiConsumer<String, List<String>> writer) {
    writer.accept(configuration.rawUserAttribute, data.rawAffiliations());
    writer.accept(configuration.affiliationTypeAttribute, data.affiliationTypes());
    writer.accept(configuration.studyProgramAttribute, data.studyPrograms());
    writer.accept(configuration.studyProgramNameAttribute, data.studyProgramNames());
    writer.accept(configuration.degreeAttribute, data.degrees());
    writer.accept(configuration.poAttribute, data.poNumbers());
    writer.accept(
        configuration.semesterAttribute, data.semesters().stream().map(String::valueOf).toList());
    writer.accept(configuration.specializationAttribute, data.specializations());
  }

  private static void synchronizeRoles(
      RealmModel realm,
      UserModel user,
      BrokeredIdentityContext context,
      MapperConfiguration configuration,
      CampusAffiliationData data) {
    Set<String> grantedRoleIds = null;
    for (Map.Entry<String, String> entry : configuration.roleNames) {
      String roleName = entry.getValue();
      RoleModel role = realm.getRole(roleName);
      if (role == null) {
        LOG.debugf(
            "Configured campus role '%s' does not exist in realm '%s'", roleName, realm.getName());
        continue;
      }
      if (context.hasMapperGrantedRole(roleName)) {
        continue;
      }

      boolean expected = data.affiliationTypes().contains(entry.getKey());
      if (expected) {
        context.addMapperGrantedRole(roleName);
      }
      if (checksRolesInDatabase(user)) {
        if (grantedRoleIds == null) {
          grantedRoleIds = grantedRoleIds(user);
        }
        if (grantedRoleIds.contains(role.getId()) == expected) {
          continue;
        }
      }
      if (expected) {
        user.grantRole(role);
      } else {
        user.deleteRoleMapping(role);
      }
    }
  }

  /**
   * Whether every grant or removal, even one without effect, is a query of its own. A cached user
   * compares in memory until something is written. Federated users are left alone because listing
   * their roles has side effects: the LDAP role mapper creates missing realm roles.
   */
  private static boolean checksRolesInDatabase(UserModel user) {
    return !isCached(user) && !user.isFederated() && StorageId.isLocalStorage(user);
  }

  private static boolean isCached(UserModel user) {
    return user instanceof CachedUserModel cached && !cached.isMarkedForEviction();
  }

  private static Set<String> grantedRoleIds(UserModel user) {
    return user.getRoleMappingsStream()
        .filter(Objects::nonNull)
        .map(RoleModel::getId)
        .collect(Collectors.toSet());
  }

  private static List<ProviderConfigProperty> createConfigProperties() {
    return List.of(
        new ProviderConfigProperty(
            SOURCE_ATTRIBUTE,
            "Source SAML attribute",
            "Wire name or FriendlyName of the multi-valued SAML attribute.",
            ProviderConfigProperty.STRING_TYPE,
            DEFAULT_SOURCE_ATTRIBUTE,
            false,
            true),
        new ProviderConfigProperty(
            RAW_USER_ATTRIBUTE,
            "Raw user attribute",
            "Keycloak user attribute that stores all incoming values unchanged.",
            ProviderConfigProperty.USER_PROFILE_ATTRIBUTE_LIST_TYPE,
            DEFAULT_RAW_USER_ATTRIBUTE,
            false,
            true),
        new ProviderConfigProperty(
            DERIVED_ATTRIBUTE_PREFIX,
            "Derived attribute prefix",
            "Prefix for affiliation-type, study-program, study-program-name, degree, po, semester,"
                + " and specialization.",
            ProviderConfigProperty.STRING_TYPE,
            DEFAULT_ATTRIBUTE_PREFIX,
            false,
            true),
        new ProviderConfigProperty(
            ROLE_PREFIX,
            "Realm role prefix",
            "Prefix for the seven managed realm roles. Missing roles are not created.",
            ProviderConfigProperty.STRING_TYPE,
            DEFAULT_ROLE_PREFIX,
            false,
            true),
        new ProviderConfigProperty(
            STUDY_PROGRAM_PATTERNS,
            "Study program patterns",
            "One CODE|DISPLAY_NAME=REGEX rule per line. Regexes are matched case-insensitively"
                + " against the complete scope.",
            ProviderConfigProperty.TEXT_TYPE,
            null,
            false,
            true));
  }

  private record ParsedAffiliations(
      MapperConfiguration configuration, List<String> values, CampusAffiliationData data) {}
}
