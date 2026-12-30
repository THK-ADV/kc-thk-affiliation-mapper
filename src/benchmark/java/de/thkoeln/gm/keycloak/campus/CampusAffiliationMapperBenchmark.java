package de.thkoeln.gm.keycloak.campus;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.xml.datatype.DatatypeFactory;
import org.keycloak.broker.provider.BrokeredIdentityContext;
import org.keycloak.broker.saml.SAMLEndpoint;
import org.keycloak.common.util.CollectionUtil;
import org.keycloak.dom.saml.v2.assertion.AssertionType;
import org.keycloak.dom.saml.v2.assertion.AttributeStatementType;
import org.keycloak.dom.saml.v2.assertion.AttributeType;
import org.keycloak.models.IdentityProviderMapperModel;
import org.keycloak.models.IdentityProviderModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.SubjectCredentialManager;
import org.keycloak.models.UserModel;
import org.keycloak.models.cache.CachedUserModel;
import org.keycloak.storage.adapter.AbstractInMemoryUserAdapter;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * CPU and allocation cost of the mapper per login, excluding the database. The mapper is shared
 * between threads because Keycloak keeps one instance per server; everything else is per request.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(2)
@Warmup(iterations = 4, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 5, time = 500, timeUnit = TimeUnit.MILLISECONDS)
public class CampusAffiliationMapperBenchmark {

  private static final List<String> AFFILIATIONS =
      List.of(
          "student@BA.IFB.IFB.F10.FHK",
          "student@IFB.IFB.F10.FHK",
          "student@IFB.F10.FHK",
          "student@F10.FHK",
          "student1@F10.FHK",
          "student@FHK",
          "student1@FHK",
          "student@BA-2.IFB.IFB.F10.FHK",
          "member@FHK",
          "assistant@INF.F10.FHK",
          "assistant@F10.FHK",
          "assistant@FHK",
          "student@R.7.BA.IFB.IFB.F10.FHK",
          "student@R.7.BA-2.IFB.IFB.F10.FHK");

  private static final IdentityProviderModel IDENTITY_PROVIDER = new IdentityProviderModel();

  static {
    IDENTITY_PROVIDER.setEnabled(true);
  }

  @State(Scope.Benchmark)
  public static class Server {
    @Param({"6", "50"})
    int patterns;

    final CampusAffiliationMapper mapper = new CampusAffiliationMapper();
    final RealmModel realm = realm();
    List<StudyProgramPattern> compiledPatterns;
    AssertionType assertion;
    AssertionType changedAssertion;
    IdentityProviderMapperModel[] mapperModels;

    @Setup
    public void setUp() throws Exception {
      String configuration = patternConfiguration(patterns);
      compiledPatterns = CampusAffiliationParser.parseStudyProgramPatterns(configuration);
      assertion = assertion(AFFILIATIONS);
      changedAssertion =
          assertion(AFFILIATIONS.stream().map(value -> value.replace("R.7", "R.8")).toList());
      mapperModels =
          new IdentityProviderMapperModel[] {
            mapperModel("mapper-1", configuration),
            mapperModel("mapper-2", configuration + "\nXYZ|Second realm=(^|\\.)XYZ(\\.|$)")
          };
    }
  }

  @State(Scope.Thread)
  public static class ExistingUser {
    BenchmarkUser user;
    boolean toggle;

    @Setup
    public void setUp(Server server) {
      user = new BenchmarkUser(server.realm);
      login(server, 0, server.assertion, user);
    }
  }

  @Benchmark
  public Object parse(Server server) {
    return CampusAffiliationParser.parse(AFFILIATIONS, server.compiledPatterns);
  }

  /** The common case: nothing changed since the previous login. */
  @Benchmark
  public Object loginUnchanged(Server server, ExistingUser existing) {
    return login(server, 0, server.assertion, existing.user);
  }

  /** The semester changes on every login. */
  @Benchmark
  public Object loginChanged(Server server, ExistingUser existing) {
    existing.toggle = !existing.toggle;
    return login(
        server, 0, existing.toggle ? server.changedAssertion : server.assertion, existing.user);
  }

  /** Two mapper instances (for example two realms) with different patterns are used in turn. */
  @Benchmark
  public Object loginTwoMappers(Server server, ExistingUser existing) {
    existing.toggle = !existing.toggle;
    return login(server, existing.toggle ? 1 : 0, server.assertion, existing.user);
  }

  private static Object login(
      Server server, int mapperIndex, AssertionType assertion, BenchmarkUser user) {
    user.evicted = false;
    KeycloakSession session = session();
    BrokeredIdentityContext context = new BrokeredIdentityContext("broker-user", IDENTITY_PROVIDER);
    context.getContextData().put(SAMLEndpoint.SAML_ASSERTION, assertion);
    // Keycloak reads the mapper models from the database twice per login; the strings are the
    // same instances within a request but never the ones of the previous request.
    IdentityProviderMapperModel model = copyOf(server.mapperModels[mapperIndex]);
    server.mapper.preprocessFederatedIdentity(session, server.realm, model, context);
    server.mapper.updateBrokeredUser(session, server.realm, user, model, context);
    return context;
  }

  private static String patternConfiguration(int count) {
    return IntStream.range(0, count)
        .mapToObj(index -> index == count / 2 ? "IFB" : "P" + (char) ('A' + index % 26) + index)
        .map(code -> code + "|Program " + code + "=(^|\\.)" + code + "(\\.|$)")
        .collect(Collectors.joining("\n"));
  }

  private static IdentityProviderMapperModel mapperModel(String id, String patterns) {
    IdentityProviderMapperModel model = new IdentityProviderMapperModel();
    model.setId(id);
    model.setConfig(
        new HashMap<>(
            Map.of(
                "source.attribute", "edupersonsopedtest",
                "raw.user.attribute", "campus-affiliation",
                "derived.attribute.prefix", "campus-",
                "role.prefix", "campus-",
                "study.program.patterns", patterns)));
    return model;
  }

  private static IdentityProviderMapperModel copyOf(IdentityProviderMapperModel original) {
    IdentityProviderMapperModel copy = new IdentityProviderMapperModel();
    copy.setId(original.getId());
    Map<String, String> config = new HashMap<>();
    original.getConfig().forEach((key, value) -> config.put(key, new String(value.toCharArray())));
    copy.setConfig(config);
    return copy;
  }

  private static AssertionType assertion(List<String> affiliations) throws Exception {
    AttributeType attribute = new AttributeType("edupersonsopedtest");
    affiliations.forEach(attribute::addAttributeValue);
    AttributeStatementType statement = new AttributeStatementType();
    for (String name : List.of("mail", "givenName", "sn", "uid")) {
      statement.addAttribute(new AttributeStatementType.ASTChoiceType(new AttributeType(name)));
    }
    statement.addAttribute(new AttributeStatementType.ASTChoiceType(attribute));
    AssertionType assertion =
        new AssertionType(
            "assertion-id",
            DatatypeFactory.newInstance().newXMLGregorianCalendar("2026-08-25T13:00:00Z"));
    assertion.addStatement(statement);
    return assertion;
  }

  private static KeycloakSession session() {
    Map<String, Object> attributes = new HashMap<>();
    return proxy(
        KeycloakSession.class,
        (name, arguments) ->
            switch (name) {
              case "getAttribute" -> attributes.get((String) arguments[0]);
              case "setAttribute" -> attributes.put((String) arguments[0], arguments[1]);
              default -> throw new UnsupportedOperationException(name);
            });
  }

  private static RealmModel realm() {
    Map<String, RoleModel> roles = new HashMap<>();
    for (String affiliation : CampusAffiliationParser.SUPPORTED_AFFILIATIONS) {
      String roleName = "campus-" + affiliation;
      roles.put(
          roleName,
          proxy(
              RoleModel.class,
              (name, arguments) ->
                  switch (name) {
                    case "getId", "getName" -> roleName;
                    case "isClientRole" -> false;
                    default -> throw new UnsupportedOperationException(name);
                  }));
    }
    return proxy(
        RealmModel.class,
        (name, arguments) ->
            switch (name) {
              case "getRole", "getRoleById" -> roles.get((String) arguments[0]);
              case "getName" -> "benchmark";
              default -> throw new UnsupportedOperationException(name);
            });
  }

  private interface Handler {
    Object invoke(String method, Object[] arguments);
  }

  private static <T> T proxy(Class<T> type, Handler handler) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (instance, method, arguments) -> {
              Object result = handler.invoke(method.getName(), arguments);
              return method.getReturnType() == void.class ? null : result;
            }));
  }

  /**
   * Behaves like Keycloak's cached user: it compares before every write, and the first real write
   * of a login marks it for eviction. Database queries are not simulated.
   */
  private static final class BenchmarkUser extends AbstractInMemoryUserAdapter
      implements CachedUserModel {
    private boolean evicted;

    BenchmarkUser(RealmModel realm) {
      super(null, realm, "user");
    }

    @Override
    public void setAttribute(String name, List<String> values) {
      List<String> current = getAttributeStream(name).sorted().collect(Collectors.toList());
      if (!CollectionUtil.collectionEquals(current, values.stream().sorted().toList())) {
        evicted = true;
        super.setAttribute(name, values);
      }
    }

    @Override
    public void removeAttribute(String name) {
      if (getFirstAttribute(name) != null) {
        evicted = true;
        super.removeAttribute(name);
      }
    }

    @Override
    public boolean isMarkedForEviction() {
      return evicted;
    }

    @Override
    public UserModel getDelegateForUpdate() {
      throw new UnsupportedOperationException();
    }

    @Override
    public void invalidate() {
      throw new UnsupportedOperationException();
    }

    @Override
    public long getCacheTimestamp() {
      return 0;
    }

    @Override
    public ConcurrentMap<?, ?> getCachedWith() {
      throw new UnsupportedOperationException();
    }

    @Override
    public SubjectCredentialManager credentialManager() {
      throw new UnsupportedOperationException();
    }
  }
}
