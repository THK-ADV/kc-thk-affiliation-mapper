package de.thkoeln.gm.keycloak.campus;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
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
import org.keycloak.provider.ProviderConfigProperty;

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
  private static final String PARSED_DATA_KEY_PREFIX =
      CampusAffiliationMapper.class.getName() + ".";
  private static final String[] COMPATIBLE_PROVIDERS = {SAMLIdentityProviderFactory.PROVIDER_ID};
  private static final List<StudyProgramPattern> DEFAULT_STUDY_PROGRAM_PATTERNS =
      CampusAffiliationParser.parseStudyProgramPatterns(
          CampusAffiliationParser.DEFAULT_STUDY_PROGRAM_PATTERNS);
  private static final List<ProviderConfigProperty> CONFIG_PROPERTIES = createConfigProperties();
  private volatile CachedStudyProgramPatterns cachedStudyProgramPatterns =
      new CachedStudyProgramPatterns(
          CampusAffiliationParser.DEFAULT_STUDY_PROGRAM_PATTERNS, DEFAULT_STUDY_PROGRAM_PATTERNS);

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
    MapperConfiguration configuration = MapperConfiguration.from(mapperModel.getConfig());
    CampusAffiliationData data = parseContext(context, configuration);
    context.getContextData().put(parsedDataKey(mapperModel), data);
    writeContextAttributes(context, configuration, data);
  }

  @Override
  public void importNewUser(
      KeycloakSession session,
      RealmModel realm,
      UserModel user,
      IdentityProviderMapperModel mapperModel,
      BrokeredIdentityContext context) {
    synchronizeUser(realm, user, mapperModel, context);
  }

  @Override
  public void updateBrokeredUser(
      KeycloakSession session,
      RealmModel realm,
      UserModel user,
      IdentityProviderMapperModel mapperModel,
      BrokeredIdentityContext context) {
    synchronizeUser(realm, user, mapperModel, context);
  }

  private void synchronizeUser(
      RealmModel realm,
      UserModel user,
      IdentityProviderMapperModel mapperModel,
      BrokeredIdentityContext context) {
    MapperConfiguration configuration = MapperConfiguration.from(mapperModel.getConfig());
    Object cachedData = context.getContextData().get(parsedDataKey(mapperModel));
    CampusAffiliationData data =
        cachedData instanceof CampusAffiliationData parsedData
            ? parsedData
            : parseContext(context, configuration);
    writeUserAttributes(user, configuration, data);
    synchronizeRoles(realm, user, context, configuration, data);
  }

  private static String parsedDataKey(IdentityProviderMapperModel mapperModel) {
    return PARSED_DATA_KEY_PREFIX + mapperModel.getId();
  }

  private CampusAffiliationData parseContext(
      BrokeredIdentityContext context, MapperConfiguration configuration) {
    List<String> values = findAttributeValues(context, configuration.sourceAttribute());
    return CampusAffiliationParser.parse(
        values, studyProgramPatterns(configuration.studyProgramPatterns()));
  }

  private List<StudyProgramPattern> studyProgramPatterns(String configuration) {
    CachedStudyProgramPatterns cached = cachedStudyProgramPatterns;
    if (cached.configuration().equals(configuration)) {
      return cached.patterns();
    }

    try {
      List<StudyProgramPattern> patterns =
          CampusAffiliationParser.parseStudyProgramPatterns(configuration);
      cachedStudyProgramPatterns = new CachedStudyProgramPatterns(configuration, patterns);
      return patterns;
    } catch (IllegalArgumentException exception) {
      LOG.warnf(
          exception,
          "Invalid study program pattern configuration; using built-in defaults for mapper %s",
          PROVIDER_ID);
      cachedStudyProgramPatterns =
          new CachedStudyProgramPatterns(configuration, DEFAULT_STUDY_PROGRAM_PATTERNS);
      return DEFAULT_STUDY_PROGRAM_PATTERNS;
    }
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

    LinkedHashSet<String> values = new LinkedHashSet<>();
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
            String text = value.toString().trim();
            if (!text.isEmpty()) {
              values.add(text);
            }
          }
        }
      }
    }
    return List.copyOf(values);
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
            context.setUserAttribute(name, values);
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
          } else {
            user.setAttribute(name, values);
          }
        });
  }

  private static void writeAttributes(
      MapperConfiguration configuration,
      CampusAffiliationData data,
      BiConsumer<String, List<String>> writer) {
    String prefix = configuration.derivedAttributePrefix();
    writer.accept(configuration.rawUserAttribute(), data.rawAffiliations());
    writer.accept(prefix + "affiliation-type", data.affiliationTypes());
    writer.accept(prefix + "study-program", data.studyPrograms());
    writer.accept(prefix + "study-program-name", data.studyProgramNames());
    writer.accept(prefix + "degree", data.degrees());
    writer.accept(prefix + "po", data.poNumbers());
    writer.accept(prefix + "semester", data.semesters());
    writer.accept(prefix + "specialization", data.specializations());
    writer.accept(prefix + "scope", data.scopes());
  }

  private static void synchronizeRoles(
      RealmModel realm,
      UserModel user,
      BrokeredIdentityContext context,
      MapperConfiguration configuration,
      CampusAffiliationData data) {
    for (String affiliation : CampusAffiliationParser.SUPPORTED_AFFILIATIONS) {
      String roleName = configuration.rolePrefix() + affiliation;
      RoleModel role = realm.getRole(roleName);
      if (role == null) {
        LOG.debugf(
            "Configured campus role '%s' does not exist in realm '%s'", roleName, realm.getName());
        continue;
      }
      if (context.hasMapperGrantedRole(roleName)) {
        continue;
      }

      if (data.affiliationTypes().contains(affiliation)) {
        context.addMapperGrantedRole(roleName);
        user.grantRole(role);
      } else {
        user.deleteRoleMapping(role);
      }
    }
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
                + " specialization and scope.",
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
            CampusAffiliationParser.DEFAULT_STUDY_PROGRAM_PATTERNS,
            false,
            true));
  }

  record MapperConfiguration(
      String sourceAttribute,
      String rawUserAttribute,
      String derivedAttributePrefix,
      String rolePrefix,
      String studyProgramPatterns) {

    static MapperConfiguration from(Map<String, String> config) {
      return new MapperConfiguration(
          valueOrDefault(config, SOURCE_ATTRIBUTE, DEFAULT_SOURCE_ATTRIBUTE),
          valueOrDefault(config, RAW_USER_ATTRIBUTE, DEFAULT_RAW_USER_ATTRIBUTE),
          valueOrDefault(config, DERIVED_ATTRIBUTE_PREFIX, DEFAULT_ATTRIBUTE_PREFIX),
          valueOrDefault(config, ROLE_PREFIX, DEFAULT_ROLE_PREFIX),
          valueOrDefault(
              config,
              STUDY_PROGRAM_PATTERNS,
              CampusAffiliationParser.DEFAULT_STUDY_PROGRAM_PATTERNS));
    }

    private static String valueOrDefault(
        Map<String, String> config, String key, String defaultValue) {
      String value = config == null ? null : config.get(key);
      return value == null || value.isBlank() ? defaultValue : value.trim();
    }
  }

  private record CachedStudyProgramPatterns(
      String configuration, List<StudyProgramPattern> patterns) {}
}
