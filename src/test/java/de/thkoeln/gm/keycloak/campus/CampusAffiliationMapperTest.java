package de.thkoeln.gm.keycloak.campus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.xml.datatype.DatatypeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.keycloak.broker.provider.BrokeredIdentityContext;
import org.keycloak.broker.provider.DefaultDataMarshaller;
import org.keycloak.broker.saml.SAMLEndpoint;
import org.keycloak.broker.saml.SAMLIdentityProviderFactory;
import org.keycloak.dom.saml.v2.assertion.AssertionType;
import org.keycloak.dom.saml.v2.assertion.AttributeStatementType;
import org.keycloak.dom.saml.v2.assertion.AttributeType;
import org.keycloak.models.IdentityProviderMapperModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.cache.CachedUserModel;
import org.mockito.InOrder;

class CampusAffiliationMapperTest {

  private static final Map<String, String> MAPPER_CONFIG =
      Map.of(
          CampusAffiliationMapper.STUDY_PROGRAM_PATTERNS,
          CampusAffiliationParserTest.STUDY_PROGRAM_PATTERN_CONFIGURATION);

  @Test
  void exposesSamlMapperMetadata() {
    CampusAffiliationMapper mapper = new CampusAffiliationMapper();

    assertThat(mapper.getId()).isEqualTo("campus-affiliation-idp-mapper");
    assertThat(mapper.getCompatibleProviders())
        .containsExactly(SAMLIdentityProviderFactory.PROVIDER_ID);
    assertThat(mapper.getConfigProperties())
        .extracting(property -> property.getName())
        .containsExactly(
            CampusAffiliationMapper.SOURCE_ATTRIBUTE,
            CampusAffiliationMapper.RAW_USER_ATTRIBUTE,
            CampusAffiliationMapper.DERIVED_ATTRIBUTE_PREFIX,
            CampusAffiliationMapper.ROLE_PREFIX,
            CampusAffiliationMapper.STUDY_PROGRAM_PATTERNS);
    assertThat(mapper.getConfigProperties().get(4).isRequired()).isTrue();
    assertThat(mapper.getConfigProperties().get(4).getDefaultValue()).isNull();
  }

  @Test
  void registersMapperThroughJavaServiceLoaderDescriptor() throws IOException {
    String resourceName = "META-INF/services/org.keycloak.broker.provider.IdentityProviderMapper";
    try (var input = getClass().getClassLoader().getResourceAsStream(resourceName)) {
      assertThat(input).isNotNull();
      assertThat(new String(input.readAllBytes(), StandardCharsets.UTF_8).trim())
          .isEqualTo(CampusAffiliationMapper.class.getName());
    }
  }

  @Test
  void synchronizesAttributesAndRolesFromSamlAssertion() throws Exception {
    CampusAffiliationMapper mapper = new CampusAffiliationMapper();
    KeycloakSession session = mock(KeycloakSession.class);
    BrokeredIdentityContext context = mock(BrokeredIdentityContext.class);
    IdentityProviderMapperModel mapperModel = mock(IdentityProviderMapperModel.class);
    RealmModel realm = mock(RealmModel.class);
    UserModel user = mock(UserModel.class);
    when(user.getId()).thenReturn("user-id");

    AssertionType assertion =
        samlAssertion("student@R.x9.BA-2.IFB.IFB.F10.FHK", "assistant@INF.F10.FHK", "member@FHK");

    Map<String, Object> contextData = new HashMap<>();
    contextData.put(SAMLEndpoint.SAML_ASSERTION, assertion);
    when(context.getContextData()).thenReturn(contextData);
    when(mapperModel.getConfig()).thenReturn(MAPPER_CONFIG);

    List<List<String>> brokerAttributeValues = new ArrayList<>();
    doAnswer(
            invocation -> {
              brokerAttributeValues.add(invocation.getArgument(1));
              return null;
            })
        .when(context)
        .setUserAttribute(anyString(), anyList());

    Map<String, RoleModel> roles = new HashMap<>();
    for (String affiliation : CampusAffiliationParser.SUPPORTED_AFFILIATIONS) {
      RoleModel role = mock(RoleModel.class);
      when(role.getId()).thenReturn(affiliation + "-id");
      roles.put(affiliation, role);
      when(realm.getRole("campus-" + affiliation)).thenReturn(role);
    }
    when(user.getRoleMappingsStream())
        .thenReturn(
            Stream.of(
                roles.get("student"),
                roles.get("professor"),
                roles.get("employee"),
                roles.get("staff")));

    mapper.preprocessFederatedIdentity(session, realm, mapperModel, context);

    assertThat(contextData).containsOnlyKeys(SAMLEndpoint.SAML_ASSERTION);
    assertThat(brokerAttributeValues)
        .isNotEmpty()
        .allSatisfy(CampusAffiliationMapperTest::assertBrokerAttributeCanBeDeserialized);

    mapper.importNewUser(session, realm, user, mapperModel, context);

    verify(user)
        .setAttribute(
            "campus-affiliation",
            List.of(
                "student@R.x9.BA-2.IFB.IFB.F10.FHK",
                "assistant@INF.F10.FHK",
                "member@FHK"));
    verify(user).setAttribute("campus-study-program", List.of("IFB"));
    verify(user).setAttribute("campus-study-program-name", List.of("Informatik"));
    verify(user).setAttribute("campus-degree", List.of("BA"));
    verify(user).setAttribute("campus-po", List.of("2"));
    verify(user).setAttribute("campus-semester", List.of("9"));

    verify(user).grantRole(roles.get("assistant"));
    verify(user).grantRole(roles.get("member"));
    verify(user, never()).grantRole(roles.get("student"));
    verify(user).deleteRoleMapping(roles.get("professor"));
    verify(user).deleteRoleMapping(roles.get("employee"));
    verify(user).deleteRoleMapping(roles.get("staff"));
    verify(user, never()).deleteRoleMapping(roles.get("faculty"));
  }

  @Test
  void readsRolesOnceAndOnlyAfterTheAttributesAreWritten() throws Exception {
    Login login = new Login(UserModel.class, "student@R.7.BA-2.IFB.F10.FHK");
    // A role that somebody else grants while the attributes are written must be noticed.
    when(login.user.getRoleMappingsStream()).thenReturn(Stream.of(login.memberRole));

    login.run(new CampusAffiliationMapper());

    InOrder order = inOrder(login.user);
    order.verify(login.user, atLeastOnce()).setAttribute(anyString(), anyList());
    order.verify(login.user, times(1)).getRoleMappingsStream();
    verify(login.user).grantRole(login.studentRole);
    verify(login.user).deleteRoleMapping(login.memberRole);
  }

  @Test
  void leavesCorrectRolesOfUncachedUserAlone() throws Exception {
    Login login = new Login(UserModel.class, "student@R.7.BA-2.IFB.F10.FHK");
    when(login.user.getRoleMappingsStream()).thenReturn(Stream.of(login.studentRole));

    login.run(new CampusAffiliationMapper());

    verify(login.user, never()).grantRole(any());
    verify(login.user, never()).deleteRoleMapping(any());
    // Mappers that run later must still know that this one is responsible for the role.
    verify(login.context).addMapperGrantedRole("campus-student");
  }

  @Test
  void leavesRoleComparisonToCachedUser() throws Exception {
    Login login = new Login(CachedUserModel.class, "student@R.7.BA-2.IFB.F10.FHK");

    login.run(new CampusAffiliationMapper());

    verify(login.user, never()).getRoleMappingsStream();
    verify(login.user).grantRole(login.studentRole);
    verify(login.user).deleteRoleMapping(login.memberRole);
  }

  @Test
  void readsRolesOnceAfterCachedUserWasEvicted() throws Exception {
    Login login = new Login(CachedUserModel.class, "student@R.7.BA-2.IFB.F10.FHK");
    when(((CachedUserModel) login.user).isMarkedForEviction()).thenReturn(true);
    when(login.user.getRoleMappingsStream()).thenReturn(Stream.of(login.studentRole));

    login.run(new CampusAffiliationMapper());

    verify(login.user, times(1)).getRoleMappingsStream();
    verify(login.user, never()).grantRole(any());
    verify(login.user, never()).deleteRoleMapping(any());
  }

  /** Listing the roles of an LDAP user creates missing realm roles. */
  @ParameterizedTest
  @CsvSource({"local-id, ldap-provider", "f:storage-provider:alice,"})
  void neverListsRolesOfFederatedUser(String userId, String federationLink) throws Exception {
    Login login = new Login(UserModel.class, "student@R.7.BA-2.IFB.F10.FHK");
    when(login.user.getId()).thenReturn(userId);
    when(login.user.isFederated()).thenReturn(federationLink != null);

    login.run(new CampusAffiliationMapper());

    verify(login.user, never()).getRoleMappingsStream();
    verify(login.user).grantRole(login.studentRole);
    verify(login.user).deleteRoleMapping(login.memberRole);
  }

  @Test
  void skipsEqualAttributesOnlyWhileUserIsCached() throws Exception {
    Map<String, List<String>> attributes = Map.of("campus-semester", List.of("7"));
    Login cached = new Login(CachedUserModel.class, "student@R.7.BA-2.IFB.F10.FHK");
    when(cached.user.getAttributes()).thenReturn(attributes);
    Login evicted = new Login(CachedUserModel.class, "student@R.7.BA-2.IFB.F10.FHK");
    when(evicted.user.getAttributes()).thenReturn(attributes);
    when(((CachedUserModel) evicted.user).isMarkedForEviction()).thenReturn(true);

    cached.run(new CampusAffiliationMapper());
    evicted.run(new CampusAffiliationMapper());

    verify(cached.user, never()).setAttribute(eq("campus-semester"), anyList());
    verify(cached.user).setAttribute("campus-degree", List.of("BA"));
    verify(evicted.user).setAttribute("campus-semester", List.of("7"));
  }

  @Test
  void stopsRelyingOnTheCacheAsSoonAsAnAttributeWasWritten() throws Exception {
    Login login = new Login(CachedUserModel.class, "student@R.7.BA-2.IFB.F10.FHK");
    CachedUserModel user = (CachedUserModel) login.user;
    when(user.getAttributes())
        .thenReturn(
            Map.of("campus-affiliation-type", List.of("student"), "campus-semester", List.of("7")));
    when(user.getRoleMappingsStream()).thenReturn(Stream.of(login.studentRole));
    doAnswer(call -> when(user.isMarkedForEviction()).thenReturn(true))
        .when(user)
        .setAttribute(eq("campus-degree"), anyList());

    login.run(new CampusAffiliationMapper());

    // Equal and written before the eviction, equal and written after it.
    verify(user, never()).setAttribute(eq("campus-affiliation-type"), anyList());
    verify(user).setAttribute("campus-semester", List.of("7"));
    verify(user, times(1)).getRoleMappingsStream();
    verify(user, never()).grantRole(any());
    verify(user, never()).deleteRoleMapping(any());
  }

  @ParameterizedTest
  @ValueSource(strings = {UserModel.EMAIL, UserModel.USERNAME})
  void leavesAttributesThatKeycloakNormalizesToKeycloak(String attribute) throws Exception {
    Login login = new Login(CachedUserModel.class, "Student@FHK");
    Map<String, String> config = new HashMap<>(MAPPER_CONFIG);
    config.put(CampusAffiliationMapper.RAW_USER_ATTRIBUTE, attribute);
    when(login.mapperModel.getConfig()).thenReturn(config);
    when(login.user.getAttributes()).thenReturn(Map.of(attribute, List.of("Student@FHK")));

    login.run(new CampusAffiliationMapper());

    verify(login.user).setAttribute(attribute, List.of("Student@FHK"));
  }

  @Test
  void keepsRolesThatAnotherMapperGranted() throws Exception {
    Login login = new Login(UserModel.class, "member@FHK");
    when(login.user.getRoleMappingsStream()).thenReturn(Stream.of(login.studentRole));
    when(login.context.hasMapperGrantedRole("campus-student")).thenReturn(true);

    login.run(new CampusAffiliationMapper());

    verify(login.user, never()).deleteRoleMapping(any());
  }

  @Test
  void picksUpEditedConfigurationAndSeparatesMapperInstances() throws Exception {
    CampusAffiliationMapper mapper = new CampusAffiliationMapper();
    Map<String, String> renamed =
        Map.of(CampusAffiliationMapper.STUDY_PROGRAM_PATTERNS, "INF|Renamed=(^|\\.)IFB(\\.|$)");
    String affiliation = "student@R.7.BA-2.IFB.F10.FHK";

    for (String[] step :
        new String[][] {{"a", "IFB"}, {"b", "INF"}, {"a", "IFB"}, {"b", "INF"}, {"a", "INF"}}) {
      Login login = new Login(UserModel.class, affiliation);
      when(login.mapperModel.getId()).thenReturn(step[0]);
      when(login.mapperModel.getConfig())
          .thenReturn(step[1].equals("IFB") ? MAPPER_CONFIG : renamed);
      login.run(mapper);
      verify(login.user).setAttribute("campus-study-program", List.of(step[1]));
    }
  }

  @Test
  void reusesParsedAffiliationsPerMapperAndOnlyForTheSameValues() throws Exception {
    CampusAffiliationMapper mapper = new CampusAffiliationMapper();
    Login login = new Login(UserModel.class, "student@R.7.BA-2.IFB.F10.FHK");
    IdentityProviderMapperModel secondModel = mock(IdentityProviderMapperModel.class);
    when(secondModel.getId()).thenReturn("second");
    when(secondModel.getConfig()).thenReturn(MAPPER_CONFIG);
    Map<String, Object> sessionAttributes = new HashMap<>();
    doAnswer(call -> sessionAttributes.put(call.getArgument(0), call.getArgument(1)))
        .when(login.session)
        .setAttribute(anyString(), any());
    when(login.session.getAttribute(anyString()))
        .thenAnswer(call -> sessionAttributes.get(call.getArgument(0, String.class)));

    // The order in which Keycloak calls two mappers of the same identity provider.
    for (var model : List.of(login.mapperModel, secondModel)) {
      mapper.preprocessFederatedIdentity(login.session, login.realm, model, login.context);
    }
    for (var model : List.of(login.mapperModel, secondModel)) {
      mapper.updateBrokeredUser(login.session, login.realm, login.user, model, login.context);
    }
    verify(login.session, times(2)).setAttribute(anyString(), any());
    verify(login.user, times(2)).setAttribute("campus-semester", List.of("7"));

    when(login.context.getContextData())
        .thenReturn(
            Map.of(SAMLEndpoint.SAML_ASSERTION, samlAssertion("student@R.8.BA-2.IFB.F10.FHK")));
    login.run(mapper);
    verify(login.user).setAttribute("campus-semester", List.of("8"));
  }

  /** One update of an existing user, with mocks for everything Keycloak provides. */
  private static final class Login {
    final KeycloakSession session = mock(KeycloakSession.class);
    final BrokeredIdentityContext context = mock(BrokeredIdentityContext.class);
    final IdentityProviderMapperModel mapperModel = mock(IdentityProviderMapperModel.class);
    final RealmModel realm = mock(RealmModel.class);
    final RoleModel studentRole = mock(RoleModel.class);
    final RoleModel memberRole = mock(RoleModel.class);
    final UserModel user;

    Login(Class<? extends UserModel> userType, String... affiliations) throws Exception {
      user = mock(userType);
      when(user.getId()).thenReturn("user-id");
      when(mapperModel.getId()).thenReturn("mapper");
      when(mapperModel.getConfig()).thenReturn(MAPPER_CONFIG);
      when(context.getContextData())
          .thenReturn(Map.of(SAMLEndpoint.SAML_ASSERTION, samlAssertion(affiliations)));
      when(studentRole.getId()).thenReturn("student-id");
      when(memberRole.getId()).thenReturn("member-id");
      when(realm.getRole("campus-student")).thenReturn(studentRole);
      when(realm.getRole("campus-member")).thenReturn(memberRole);
    }

    void run(CampusAffiliationMapper mapper) {
      mapper.updateBrokeredUser(session, realm, user, mapperModel, context);
    }
  }

  private static void assertBrokerAttributeCanBeDeserialized(List<String> values) {
    assertThat(values).isExactlyInstanceOf(ArrayList.class);
    DefaultDataMarshaller marshaller = new DefaultDataMarshaller();
    String serialized = marshaller.serialize(values);
    Object deserialized = marshaller.deserialize(serialized, ArrayList.class);

    assertThat(deserialized).isEqualTo(values);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("studyProgramExamples")
  void parsesAndMapsCompleteStudyProgramAffiliation(
      String description,
      String rawAffiliation,
      String studyProgram,
      String studyProgramName,
      String degree,
      String po,
      String semester,
      String specialization)
      throws Exception {
    CampusAffiliationMapper mapper = new CampusAffiliationMapper();
    KeycloakSession session = mock(KeycloakSession.class);
    BrokeredIdentityContext context = mock(BrokeredIdentityContext.class);
    IdentityProviderMapperModel mapperModel = mock(IdentityProviderMapperModel.class);
    RealmModel realm = mock(RealmModel.class);
    UserModel user = mock(UserModel.class);
    when(user.getId()).thenReturn("user-id");
    RoleModel studentRole = mock(RoleModel.class);

    AssertionType assertion = samlAssertion(rawAffiliation);

    Map<String, Object> contextData = new HashMap<>();
    contextData.put(SAMLEndpoint.SAML_ASSERTION, assertion);
    when(context.getContextData()).thenReturn(contextData);
    when(mapperModel.getConfig()).thenReturn(MAPPER_CONFIG);
    when(realm.getRole("campus-student")).thenReturn(studentRole);

    Map<String, List<String>> mappedAttributes = new HashMap<>();
    doAnswer(
            invocation -> {
              String name = invocation.getArgument(0);
              List<String> values = invocation.getArgument(1);
              mappedAttributes.put(name, List.copyOf(values));
              return null;
            })
        .when(user)
        .setAttribute(anyString(), anyList());
    doAnswer(
            invocation -> {
              mappedAttributes.remove(invocation.getArgument(0, String.class));
              return null;
            })
        .when(user)
        .removeAttribute(anyString());

    mapper.importNewUser(session, realm, user, mapperModel, context);

    Map<String, List<String>> expectedAttributes =
        new HashMap<>(
            Map.of(
                "campus-affiliation", List.of(rawAffiliation),
                "campus-affiliation-type", List.of("student"),
                "campus-degree", List.of(degree),
                "campus-po", List.of(po),
                "campus-semester", List.of(semester)));
    if (studyProgram != null) {
      expectedAttributes.put("campus-study-program", List.of(studyProgram));
      expectedAttributes.put("campus-study-program-name", List.of(studyProgramName));
    }
    if (specialization != null) {
      expectedAttributes.put("campus-specialization", List.of(specialization));
    }

    assertThat(mappedAttributes)
        .as(description)
        .containsExactlyInAnyOrderEntriesOf(expectedAttributes);
    verify(user).grantRole(studentRole);
  }

  private static AssertionType samlAssertion(String... affiliations) throws Exception {
    AssertionType assertion =
        new AssertionType(
            "assertion-id",
            DatatypeFactory.newInstance().newXMLGregorianCalendar("2026-08-25T13:00:00Z"));
    AttributeType attribute = new AttributeType("edupersonsopedtest");
    attribute.setFriendlyName("Identity");
    for (String affiliation : affiliations) {
      attribute.addAttributeValue(affiliation);
    }
    AttributeStatementType statement = new AttributeStatementType();
    statement.addAttribute(new AttributeStatementType.ASTChoiceType(attribute));
    assertion.addStatement(statement);
    return assertion;
  }

  private static Stream<Arguments> studyProgramExamples() {
    return Stream.of(
        Arguments.of(
            "Informatik Bachelor",
            "student@R.7.BA-2.IFB.IFB.F10.FHK",
            "IFB",
            "Informatik",
            "BA",
            "2",
            "7",
            null),
        Arguments.of(
            "Medieninformatik Master",
            "student@R.5.MA-5.MI4.MIM.F10.FHK",
            "MIM",
            "Medieninformatik",
            "MA",
            "5",
            "5",
            null),
        Arguments.of(
            "Digital Sciences Master mit Software Architecture",
            "student@R.3.MA-1.SOA.DSS.F10.FHK",
            "DSS",
            "Digital Sciences",
            "MA",
            "1",
            "3",
            "SOA"),
        Arguments.of(
            "IT-Management Bachelor",
            "student@R.7.BA-2.ITB.ITM.F10.FHK",
            "ITM",
            "IT-Management",
            "BA",
            "2",
            "7",
            null),
        Arguments.of(
            "Wirtschaftsinformatik Bachelor",
            "student@R.5.BA-5.BWI.WII.F10.FHK",
            "WII",
            "Wirtschaftsinformatik",
            "BA",
            "5",
            "5",
            null),
        Arguments.of(
            "Unbekannter Studiengang mit generischen Studienmetadaten",
            "student@R.4.BA-9.XYZ.F10.FHK",
            null,
            null,
            "BA",
            "9",
            "4",
            null));
  }
}
