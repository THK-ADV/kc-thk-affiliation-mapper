package de.thkoeln.gm.keycloak.campus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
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
import org.junit.jupiter.params.provider.MethodSource;
import org.keycloak.broker.provider.BrokeredIdentityContext;
import org.keycloak.broker.provider.DefaultDataMarshaller;
import org.keycloak.broker.saml.SAMLEndpoint;
import org.keycloak.broker.saml.SAMLIdentityProviderFactory;
import org.keycloak.dom.saml.v2.assertion.AssertionType;
import org.keycloak.dom.saml.v2.assertion.AttributeStatementType;
import org.keycloak.dom.saml.v2.assertion.AttributeType;
import org.keycloak.models.IdentityProviderMapperModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.UserModel;

class CampusAffiliationMapperTest {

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
    BrokeredIdentityContext context = mock(BrokeredIdentityContext.class);
    IdentityProviderMapperModel mapperModel = mock(IdentityProviderMapperModel.class);
    RealmModel realm = mock(RealmModel.class);
    UserModel user = mock(UserModel.class);

    AssertionType assertion =
        new AssertionType(
            "assertion-id",
            DatatypeFactory.newInstance().newXMLGregorianCalendar("2026-08-25T13:00:00Z"));
    AttributeType attribute = new AttributeType("edupersonsopedtest");
    attribute.setFriendlyName("Identity");
    attribute.addAttributeValue("student@R.7.BA-2.IFB.IFB.F10.FHK");
    attribute.addAttributeValue("assistant@INF.F10.FHK");
    attribute.addAttributeValue("member@FHK");
    AttributeStatementType statement = new AttributeStatementType();
    statement.addAttribute(new AttributeStatementType.ASTChoiceType(attribute));
    assertion.addStatement(statement);

    Map<String, Object> contextData = new HashMap<>();
    contextData.put(SAMLEndpoint.SAML_ASSERTION, assertion);
    when(context.getContextData()).thenReturn(contextData);
    when(mapperModel.getConfig()).thenReturn(Map.of());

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
      roles.put(affiliation, role);
      when(realm.getRole("campus-" + affiliation)).thenReturn(role);
    }

    mapper.preprocessFederatedIdentity(null, realm, mapperModel, context);

    assertThat(contextData).containsOnlyKeys(SAMLEndpoint.SAML_ASSERTION);
    assertThat(brokerAttributeValues)
        .isNotEmpty()
        .allSatisfy(CampusAffiliationMapperTest::assertBrokerAttributeCanBeDeserialized);

    mapper.importNewUser(null, realm, user, mapperModel, context);

    verify(user)
        .setAttribute(
            "campus-affiliation",
            java.util.List.of(
                "student@R.7.BA-2.IFB.IFB.F10.FHK", "assistant@INF.F10.FHK", "member@FHK"));
    verify(user).setAttribute("campus-study-program", java.util.List.of("IFB"));
    verify(user).setAttribute("campus-study-program-name", java.util.List.of("Informatik"));
    verify(user).setAttribute("campus-degree", java.util.List.of("BA"));
    verify(user).setAttribute("campus-po", java.util.List.of("2"));
    verify(user).setAttribute("campus-semester", java.util.List.of("7"));

    verify(user).grantRole(roles.get("student"));
    verify(user).grantRole(roles.get("assistant"));
    verify(user).grantRole(roles.get("member"));
    verify(user).deleteRoleMapping(roles.get("professor"));
    verify(user).deleteRoleMapping(roles.get("employee"));
    verify(user).deleteRoleMapping(roles.get("staff"));
    verify(user).deleteRoleMapping(roles.get("faculty"));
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
    BrokeredIdentityContext context = mock(BrokeredIdentityContext.class);
    IdentityProviderMapperModel mapperModel = mock(IdentityProviderMapperModel.class);
    RealmModel realm = mock(RealmModel.class);
    UserModel user = mock(UserModel.class);
    RoleModel studentRole = mock(RoleModel.class);

    AssertionType assertion =
        new AssertionType(
            "assertion-" + (studyProgram == null ? "unknown" : studyProgram),
            DatatypeFactory.newInstance().newXMLGregorianCalendar("2026-08-25T13:00:00Z"));
    AttributeType attribute = new AttributeType("edupersonsopedtest");
    attribute.setFriendlyName("Identity");
    attribute.addAttributeValue(rawAffiliation);
    AttributeStatementType statement = new AttributeStatementType();
    statement.addAttribute(new AttributeStatementType.ASTChoiceType(attribute));
    assertion.addStatement(statement);

    Map<String, Object> contextData = new HashMap<>();
    contextData.put(SAMLEndpoint.SAML_ASSERTION, assertion);
    when(context.getContextData()).thenReturn(contextData);
    when(mapperModel.getConfig()).thenReturn(Map.of());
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

    mapper.importNewUser(null, realm, user, mapperModel, context);

    String scope = rawAffiliation.substring(rawAffiliation.indexOf('@') + 1);
    Map<String, List<String>> expectedAttributes =
        new HashMap<>(
            Map.of(
                "campus-affiliation", List.of(rawAffiliation),
                "campus-affiliation-type", List.of("student"),
                "campus-degree", List.of(degree),
                "campus-po", List.of(po),
                "campus-semester", List.of(semester),
                "campus-scope", List.of(scope)));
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
