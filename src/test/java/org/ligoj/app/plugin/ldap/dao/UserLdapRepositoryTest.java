/*
 * Licensed under MIT (https://github.com/ligoj/ligoj/blob/master/LICENSE)
 */
package org.ligoj.app.plugin.ldap.dao;

import org.apache.commons.collections4.MapUtils;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ligoj.app.iam.CompanyOrg;
import org.ligoj.app.iam.GroupOrg;
import org.ligoj.app.iam.UserOrg;
import org.ligoj.app.plugin.id.dao.AbstractMemCacheRepository;
import org.ligoj.bootstrap.MatcherUtil;
import org.ligoj.bootstrap.core.resource.BusinessException;
import org.ligoj.bootstrap.core.validation.ValidationJsonException;
import org.mockito.ArgumentMatchers;
import org.springframework.ldap.NameAlreadyBoundException;
import org.springframework.ldap.NameNotFoundException;
import org.springframework.ldap.OperationNotSupportedException;
import org.springframework.ldap.core.*;
import org.springframework.ldap.core.support.AbstractContextMapper;

import javax.naming.AuthenticationException;
import javax.naming.Name;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.directory.InvalidAttributeValueException;
import javax.naming.directory.ModificationItem;
import javax.naming.directory.SearchControls;
import javax.naming.directory.SearchResult;
import javax.naming.ldap.Control;
import javax.naming.ldap.LdapContext;
import javax.naming.ldap.PagedResultsControl;
import javax.naming.ldap.PagedResultsResponseControl;
import java.io.IOException;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.*;

/**
 * Test class of {@link UserLdapRepository}
 */
class UserLdapRepositoryTest {
	private static final long LOCKED_DATE = 1517908964000L;
	private static final long ONE_HOUR_MS = 60 * 60 * 1000;
	private static final String TEST_USER = "user1";

	private UserLdapRepository repository;

	@BeforeEach
	void init() {
		repository = new UserLdapRepository();
		repository.setCacheRepository(newCacheRepository());
	}

	/**
	 * A cache without users: a password write marks the in-memory user secured, when there is one.
	 */
	private static CacheLdapRepository newCacheRepository() {
		final var cache = mock(CacheLdapRepository.class);
		when(cache.getData()).thenReturn(Map.of(AbstractMemCacheRepository.CacheDataType.USER, new java.util.HashMap<>()));
		return cache;
	}

	@Test
	void findAllPagedSortByCustomAttribute() {
		// Users in one company, sorted by a custom attribute, id fallback for the absent value
		final var company = new org.ligoj.app.iam.CompanyOrg("ou=c,dc=s", "c");
		final var users = new java.util.LinkedHashMap<String, UserOrg>();
		for (final var e : new String[][] { { "u-c", "A2" }, { "u-a", "B1" }, { "u-b", null } }) {
			final var user = new UserOrg();
			user.setId(e[0]);
			user.setCompany("c");
			if (e[1] != null) {
				user.setCustomAttributes(java.util.Map.of("badge", e[1]));
			}
			users.put(e[0], user);
		}
		final var localRepository = new UserLdapRepository() {
			@Override
			public Map<String, UserOrg> findAll() {
				return users;
			}
		};
		final var companyRepository = org.mockito.Mockito.mock(CompanyLdapRepository.class);
		org.mockito.Mockito.when(companyRepository.findAll()).thenReturn(java.util.Map.of("c", company));
		org.springframework.test.util.ReflectionTestUtils.setField(localRepository, "companyRepository", companyRepository);
		org.springframework.test.util.ReflectionTestUtils.setField(localRepository, "inMemoryPagination",
				new org.ligoj.bootstrap.core.json.InMemoryPagination());

		final var page = localRepository.findAll(null, java.util.Set.of("c"), null, org.springframework.data.domain.PageRequest.of(0, 10,
				org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.ASC, "customAttributes.badge")));
		// Absent value sorts first (empty), then A2, then B1
		Assertions.assertEquals(java.util.List.of("u-b", "u-c", "u-a"),
				page.getContent().stream().map(UserOrg::getId).toList());

		// Unknown non-custom property falls back to the login comparator
		final var byLogin = localRepository.findAll(null, java.util.Set.of("c"), null, org.springframework.data.domain.PageRequest.of(0, 10,
				org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.ASC, "unknown")));
		Assertions.assertEquals(java.util.List.of("u-a", "u-b", "u-c"),
				byLogin.getContent().stream().map(UserOrg::getId).toList());
	}

	/**
	 * The free-text criterion also matches the custom attribute values: the visual identifier
	 * ({@code service:id:visual-id-name = customAttributes.<x>}) shown by the UI is searchable.
	 */
	@Test
	void findAllCriteriaCustomAttribute() {
		final var company = new org.ligoj.app.iam.CompanyOrg("ou=c,dc=s", "c");
		final var users = new java.util.LinkedHashMap<String, UserOrg>();
		for (final var e : new String[][] { { "ragnar", "UID Ragnar" }, { "other", "UID Other" }, { "bare", null } }) {
			final var user = new UserOrg();
			user.setId(e[0]);
			user.setFirstName(e[0]);
			user.setCompany("c");
			user.setMails(java.util.List.of(e[0] + "@sample.com"));
			if (e[1] != null) {
				user.setCustomAttributes(java.util.Map.of("uidFonctionnel", e[1]));
			}
			users.put(e[0], user);
		}
		final var localRepository = new UserLdapRepository() {
			@Override
			public Map<String, UserOrg> findAll() {
				return users;
			}
		};
		final var companyRepository = org.mockito.Mockito.mock(CompanyLdapRepository.class);
		org.mockito.Mockito.when(companyRepository.findAll()).thenReturn(java.util.Map.of("c", company));
		org.springframework.test.util.ReflectionTestUtils.setField(localRepository, "companyRepository", companyRepository);
		org.springframework.test.util.ReflectionTestUtils.setField(localRepository, "inMemoryPagination",
				new org.ligoj.bootstrap.core.json.InMemoryPagination());
		final var pageable = org.springframework.data.domain.PageRequest.of(0, 10);

		Assertions.assertEquals(java.util.List.of("ragnar"),
				localRepository.findAll(null, java.util.Set.of("c"), "uid ragnar", pageable).getContent().stream().map(UserOrg::getId).toList());
		Assertions.assertEquals(java.util.List.of("other", "ragnar"),
				localRepository.findAll(null, java.util.Set.of("c"), "UID ", pageable).getContent().stream().map(UserOrg::getId).toList());
		// The regular attributes still match, and a user without custom attributes is safe
		Assertions.assertEquals(java.util.List.of("bare"),
				localRepository.findAll(null, java.util.Set.of("c"), "bare@", pageable).getContent().stream().map(UserOrg::getId).toList());
		Assertions.assertEquals(3, localRepository.findAll(null, java.util.Set.of("c"), null, pageable).getTotalElements());
	}

	@Test
	void toCompanyNoMatch() {
		repository.setCompanyPattern("[^,]+,ou=([^,]+),.*");
		Assertions.assertNull(repository.toCompany("any"));
	}

	@Test
	void toCompanyNoCaptureNoMatch() {
		repository.setCompanyPattern("[^,]+,ou=[^,]+,.*");
		Assertions.assertEquals("[^,]+,ou=[^,]+,.*", repository.toCompany("company"));
	}

	@Test
	void toCompanyNoCaptureMatch() {
		repository.setCompanyPattern("[^,]+,ou=[^,]+,.*");
		Assertions.assertNull(repository.toCompany("uid=some,ou=company,ou=fr"));
	}

	@Test
	void toCompanyConstant() {
		repository.setCompanyPattern("const");
		Assertions.assertEquals("const", repository.toCompany("uid=some,ou=company,dc=ex,dc=fr"));
	}

	@Test
	void toCompany() {
		repository.setCompanyPattern("[^,]+,ou=([^,]+),.*");
		Assertions.assertEquals("company", repository.toCompany("uid=some,ou=company,dc=ex,dc=fr"));
		Assertions.assertEquals("company", repository.toCompany("uid=some,ou=company,dc=ex"));
	}

	@Test
	void getAuthenticateProperty() {
		repository.setUidAttribute("my-uid");
		Assertions.assertEquals("my-uid", repository.getAuthenticateProperty("some"));
	}

	@Test
	void getAuthenticatePropertyMail() {
		Assertions.assertEquals("mail", repository.getAuthenticateProperty("my@mail.com"));
	}

	@Test
	void clearPassword() {
		var user = new UserOrg();
		user.setDn("dc=sample,dc=com");
		final var passwords = new UserLdapRepository() {
			@Override
			public boolean isClearPassword() {
				return true;
			}

			@Override
			public void set(final Name dn, final String attribute, final String value) {
				Assertions.assertEquals("test", value);
			}

		};
		passwords.setCacheRepository(newCacheRepository());
		passwords.setPassword(user, "test");
	}

	@Test
	void digest() {
		UserOrg user = new UserOrg();
		user.setDn("dc=sample,dc=com");
		final var passwords = new UserLdapRepository() {
			@Override
			public boolean isClearPassword() {
				return false;
			}

			@Override
			public void set(final Name dn, final String attribute, final String value) {
				Assertions.assertTrue(value.startsWith("{SSHA}"));
			}

		};
		passwords.setCacheRepository(newCacheRepository());
		passwords.setPassword(user, "test");
	}

	@Test
	void capture() {
		final var entry = mock(LdapEntryIdentification.class);
		Assertions.assertNull(new UserLdapRepository.CaptureAuthenticatedLdapEntryContextCallback().mapWithContext(null, entry));
	}

	@Test
	void toUser() {
		var repository = new UserLdapRepository() {
			@Override
			public UserOrg findById(final String login) {
				final var userLdap = new UserOrg();
				userLdap.setId(login);
				userLdap.setFirstName("First");
				return userLdap;
			}

		};
		Assertions.assertEquals(TEST_USER, repository.toUser(TEST_USER).getId());
		Assertions.assertEquals("First", repository.toUser(TEST_USER).getFirstName());
	}

	@Test
	void toUserNotExist() {
		var repository = new UserLdapRepository() {
			@Override
			public UserOrg findById(final String login) {
				return null;
			}

			@Override
			public Map<String, UserOrg> findAll() {
				return Collections.emptyMap();
			}
		};
		Assertions.assertEquals(TEST_USER, repository.toUser(TEST_USER).getId());
		Assertions.assertNull(repository.toUser(TEST_USER).getFirstName());
	}

	@Test
	void toUserNull() {
		Assertions.assertNull(repository.toUser(null));
	}

	@Test
	void toUserByMail() {
		final var user1Alias = new UserOrg();
		user1Alias.setMails(List.of("personal@sample.com", "user1@sample.com"));
		user1Alias.setId(TEST_USER);
		var repository = new UserLdapRepository() {
			@Override
			public UserOrg findById(final String login) {
				return null;
			}

			@Override
			public Map<String, UserOrg> findAll() {
				return Map.of("user2", new UserOrg(), TEST_USER, user1Alias);
			}

		};
		Assertions.assertEquals(TEST_USER, repository.toUser("user1@sample.com").getId());
		Assertions.assertEquals("jdoe", repository.toUser("jdoe").getId());
	}

	@Test
	void toUserByCustomAttributeCaseSensitive() {
		// The login attribute must be declared exactly as the custom attribute: no case-insensitive lookup
		final var user1Alias = new UserOrg();
		user1Alias.setCustomAttributes(Map.of("uidFonctionnel", "F123"));
		user1Alias.setId(TEST_USER);
		var repository = new UserLdapRepository() {
			@Override
			public UserOrg findById(final String login) {
				return null;
			}
			@Override
			public Map<String, UserOrg> findAll() {
				return Map.of("user2", new UserOrg(), TEST_USER, user1Alias);
			}
		};
		repository.setLoginAttributes(List.of("uid", "uidfonctionnel"));
		Assertions.assertEquals("F123", repository.toUser("F123").getId());
		repository.setLoginAttributes(List.of("uid", "uidFonctionnel"));
		Assertions.assertEquals(TEST_USER, repository.toUser("F123").getId());
	}

	@Test
	void toUserByCustomAttribute() {
		final var user1Alias = new UserOrg();
		user1Alias.setCustomAttributes(Map.of("mail", "user1@sample.com"));
		user1Alias.setId(TEST_USER);
		var repository = new UserLdapRepository() {
			@Override
			public UserOrg findById(final String login) {
				return null;
			}

			@Override
			public Map<String, UserOrg> findAll() {
				return Map.of("user2", new UserOrg(), TEST_USER, user1Alias);
			}

		};
		Assertions.assertEquals(TEST_USER, repository.toUser("user1@sample.com").getId());
		Assertions.assertEquals("not_found", repository.toUser("not_found").getId());
	}

	@SuppressWarnings("unchecked")
	@Test
	void getToken() {
		final var mock = mock(LdapTemplate.class);
		final var dirCtx = mock(DirContextOperations.class);
		when(mock.search((String) ArgumentMatchers.any(), ArgumentMatchers.any(), (ContextMapper<String>) ArgumentMatchers.any())).thenAnswer(i -> {
			((AbstractContextMapper<DirContextOperations>) i.getArgument(2)).mapFromContext(dirCtx);
			return Collections.singletonList("token");
		});
		repository.setTemplate(mock);
		Assertions.assertEquals("token", repository.getToken(TEST_USER));
	}

	@SuppressWarnings("unchecked")
	@Test
	void getTokenNotExists() {
		final var mock = mock(LdapTemplate.class);
		when(mock.search((String) ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(ContextMapper.class)))
				.thenReturn(Collections.emptyList());
		repository.setTemplate(mock);
		Assertions.assertNull(repository.getToken("any"));
	}

	@Test
	void findByIdExpectedNotVisibleCompany() {
		var repository = new UserLdapRepository() {
			@Override
			public UserOrg findById(final String login) {
				var user = new UserOrg();
				user.setId(login);
				return user;
			}
		};
		repository.setCompanyRepository(mock(CompanyLdapRepository.class));
		MatcherUtil.assertThrows(Assertions.assertThrows(ValidationJsonException.class, () -> repository.findByIdExpected(TEST_USER, "user2")), "id",
				"unknown-id");
	}

	@Test
	void findByIdExpected() {
		var repository = new UserLdapRepository() {
			@Override
			public UserOrg findById(final String login) {
				UserOrg user = new UserOrg();
				user.setId(login);
				user.setCompany("company");
				return user;
			}
		};
		var mock = mock(CompanyLdapRepository.class);
		when(mock.findById(TEST_USER, "company")).thenReturn(new CompanyOrg("", ""));
		repository.setCompanyRepository(mock);
		repository.findByIdExpected(TEST_USER, "user2");
	}

	@Test
	void setPassword() throws NamingException {
		final var mockCtx = setPassword("old-password", "new-password");
		verify(mockCtx).modifyAttributes(ArgumentMatchers.eq("cn=Any"), ArgumentMatchers.any(ModificationItem[].class));
		verify(mockCtx).addToEnvironment("java.naming.security.credentials", "old-password");
	}

	private LdapContext setPassword(final String password, final String newPassword) {
		final var user = new UserOrg();
		user.setDn("cn=Any");
		final LdapContext mockCtx = newLdapContext();
		repository.setPassword(user, password, newPassword);
		return mockCtx;
	}

	@Test
	void setPasswordNullOldPassword() throws NamingException {
		final var mockCtx = setPassword(null, "new-password");
		verify(mockCtx).modifyAttributes(ArgumentMatchers.eq("cn=Any"), ArgumentMatchers.any(ModificationItem[].class));
		verify(mockCtx).addToEnvironment(ArgumentMatchers.eq("java.naming.security.credentials"), ArgumentMatchers.anyString());
	}

	@Test
	void setPasswordBadPassword() throws NamingException {
		final var user = new UserOrg();
		user.setDn("cn=Any");
		final var mockCtx = newLdapContext();
		doThrow(new AuthenticationException()).when(mockCtx).modifyAttributes(ArgumentMatchers.eq("cn=Any"),
				ArgumentMatchers.any(ModificationItem[].class));
		MatcherUtil.assertThrows(
				Assertions.assertThrows(ValidationJsonException.class, () -> repository.setPassword(user, "wrong-old-password", "new-password")), "password",
				"login");
	}

	@Test
	void setPasswordPolicyFail() throws NamingException {
		final var user = new UserOrg();
		user.setDn("cn=Any");
		final var mockCtx = newLdapContext();
		doThrow(new InvalidAttributeValueException()).when(mockCtx).modifyAttributes(ArgumentMatchers.eq("cn=Any"),
				ArgumentMatchers.any(ModificationItem[].class));
		MatcherUtil.assertThrows(Assertions.assertThrows(ValidationJsonException.class, () -> repository.setPassword(user, "old-password", "weak-password")),
				"password", "password-policy");
	}

	@Test
	void newUser() {
		var user = new UserOrg();
		final var lastContext = new ThreadLocal<DirContextOperations>();
		user.setDn("uid=sample,dc=com");
		user.setCustomAttributes(Map.of("mail", "any.sample.com"));
		final var repository = new UserLdapRepository() {
			@Override
			public Name buildDn(final UserOrg entry) {
				return org.springframework.ldap.support.LdapUtils.newLdapName("uid=sample,dc=com");
			}

			@Override
			protected void mapToContext(final UserOrg entry, final DirContextOperations context) {
				super.mapToContext(entry, context);
				lastContext.set(context);
			}

			@Override
			public void set(final Name dn, final String attribute, final String value) {
				Assertions.assertEquals("test", value);
			}

		};
		repository.classNames = new String[] { "posixAccount" };
		repository.classNamesCreate = repository.classNames;
		repository.setTemplate(mock(LdapTemplate.class));
		repository.cacheRepository = mock(CacheLdapRepository.class);
		repository.setCustomAttributes(new String[] { "mail" });
		repository.create(user);
		Assertions.assertEquals("200", lastContext.get().getObjectAttribute("gidNumber"));
		Assertions.assertEquals("200", lastContext.get().getObjectAttribute("uidNumber"));
		Assertions.assertEquals("any.sample.com", lastContext.get().getObjectAttribute("mail"));
		Assertions.assertEquals("/dev/null", lastContext.get().getObjectAttribute("homeDirectory"));
	}

	@SuppressWarnings("unchecked")
	private LdapContext newLdapContext() {
		final var mock = mock(LdapTemplate.class);
		repository.setTemplate(mock);

		final var mockCtx = mock(LdapContext.class);
		when(mock.executeReadWrite((ContextExecutor<Object>) ArgumentMatchers.any(ContextExecutor.class)))
				.then(invocation -> ((ContextExecutor<Object>) invocation.getArgument(0)).executeWithContext(mockCtx));
		return mockCtx;
	}

	@Test
	void validLdapDate() {// <1517908964000> but was: <1517912564000>
		final var ldapDate = "20180206102244Z";
		final var date = repository.parseLdapDate(ldapDate);
		Assertions.assertTrue(date.compareTo(Instant.ofEpochMilli(LOCKED_DATE)) <= ONE_HOUR_MS, "Was :" + date);
	}

	@Test
	void notValidLdapDate() {
		final var ldapDate = "20180206102244";
		Assertions.assertThrows(BusinessException.class, () -> repository.parseLdapDate(ldapDate));
	}

	@SuppressWarnings("unchecked")
	@Test
	void checkUserStatus() {
		final var user = new UserOrg();
		// The lookup filters on the identifier, a null value is rejected by Spring LDAP
		user.setId("fdaugan");
		final var mock = mock(LdapTemplate.class);
		final var dirCtx = mock(DirContextOperations.class);
		when(mock.search((String) ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.eq(2), ArgumentMatchers.any(),
				(ContextMapper<UserOrg>) ArgumentMatchers.any())).thenAnswer(i -> {
					((AbstractContextMapper<DirContextOperations>) i.getArgument(4)).mapFromContext(dirCtx);
					user.setLocked(Instant.ofEpochMilli(LOCKED_DATE));
					user.setLockedBy("_password_policy");
					return null;
				});
		when(dirCtx.attributeExists(ArgumentMatchers.any())).thenReturn(true);
		when(dirCtx.getStringAttribute(ArgumentMatchers.any())).thenReturn("20180206102244Z");
		repository.setTemplate(mock);
		repository.checkLockStatus(user);

		Assertions.assertTrue(user.getLocked().compareTo(Instant.ofEpochMilli(LOCKED_DATE)) <= ONE_HOUR_MS, "Was :" + user.getLocked());
	}

	@SuppressWarnings("unchecked")
	@Test
	void blockedUserByPPolicy() {
		final var user = new UserOrg();
		user.setDn("cn=Any");
		user.setCustomAttributes(Map.of("mail", "locked@sample.com"));
		final var mock = mock(LdapTemplate.class);
		final var dirCtx = mock(DirContextOperations.class);

		// No paging: regular searches, the users then the password presence
		final var contextSource = mock(org.springframework.ldap.core.ContextSource.class);
		when(mock.getContextSource()).thenReturn(contextSource);
		when(contextSource.getReadOnlyContext()).thenThrow(new OperationNotSupportedException(null));
		when(mock.search((String) ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(SearchControls.class),
				(ContextMapper<UserOrg>) ArgumentMatchers.any())).thenAnswer(i -> {
					((AbstractContextMapper<DirContextOperations>) i.getArgument(3)).mapFromContext(dirCtx);
					user.setLocked(Instant.ofEpochMilli(LOCKED_DATE));
					user.setLockedBy("_password_policy");
					return Collections.singletonList(user);
				}).thenReturn(Collections.emptyList());

		when(dirCtx.getDn()).thenReturn(org.springframework.ldap.support.LdapUtils.newLdapName("cn=Any"));
		when(dirCtx.attributeExists(ArgumentMatchers.any())).thenReturn(true);
		when(dirCtx.getStringAttribute(ArgumentMatchers.any())).then(invocation -> {
			var arg0 = (String) invocation.getArgument(0);
			if ("not-existing".equals(arg0)) {
				return null;
			}
			return "20180206102244Z";
		});

		repository.setTemplate(mock);
		repository.setCustomAttributes(new String[] { "mail", "not-existing" });
		final Map<String, GroupOrg> groups = MapUtils.EMPTY_SORTED_MAP;
		repository.findAllNoCache(groups);

		Assertions.assertEquals(LOCKED_DATE, user.getLocked().toEpochMilli());
	}

	@Test
	void bindExistingUser() {
		final var mock = mock(LdapTemplate.class);
		final var dirCtx = mock(DirContextAdapter.class);
		doThrow(NameAlreadyBoundException.class).when(mock).bind(dirCtx);
		when(dirCtx.getDn()).thenReturn(org.springframework.ldap.support.LdapUtils.newLdapName("cn=Any"));
		repository.setTemplate(mock);
		Assertions.assertThrows(ValidationJsonException.class, () -> repository.bind(dirCtx));
	}

	@Test
	void unbindDeletedUser() {
		final var template = mock(LdapTemplate.class);
		doThrow(NameNotFoundException.class).when(template).unbind("cn=Any", true);
		repository.setTemplate(template);
		repository.unbind("cn=Any");
	}

	/**
	 * A server without paging: one regular search for the users, and one for the password presence.
	 */
	@SuppressWarnings("unchecked")
	@Test
	void findAllNoCacheOperationNotSupportedException() {
		final var repository = new UserLdapRepository();
		final var template = mock(LdapTemplate.class);
		final var contextSource = mock(org.springframework.ldap.core.ContextSource.class);
		when(template.getContextSource()).thenReturn(contextSource);
		when(contextSource.getReadOnlyContext()).thenThrow(new OperationNotSupportedException(null));
		repository.setTemplate(template);
		final var user = new UserOrg();
		user.setId(TEST_USER);
		user.setDn("uid=user1,ou=c,dc=s");
		when(template.search(ArgumentMatchers.nullable(String.class), anyString(), any(SearchControls.class), any(ContextMapper.class)))
				.thenReturn(List.of(user)).thenReturn(List.of("uid=user1,ou=c,dc=s"));
		final var users = repository.findAllNoCache(Collections.emptyMap());
		Assertions.assertTrue(users.get(TEST_USER).isSecured());
	}

	/**
	 * A server or a proxy answering without the paging response control: one page, never an endless loop.
	 */
	@Test
	void findAllNoCacheWithoutPagingResponse() throws javax.naming.NamingException {
		final var repository = new UserLdapRepository();
		repository.setBaseDn("ou=people,dc=sample,dc=com");
		final var template = mock(LdapTemplate.class);
		final var contextSource = mock(org.springframework.ldap.core.ContextSource.class);
		final var context = mock(javax.naming.ldap.LdapContext.class);
		when(template.getContextSource()).thenReturn(contextSource);
		when(contextSource.getReadOnlyContext()).thenReturn(context);
		final NamingEnumeration<SearchResult> none = mock();
		when(context.search(any(Name.class), anyString(), any(SearchControls.class))).thenReturn(none);
		when(context.search(anyString(), anyString(), any(SearchControls.class))).thenReturn(none);
		repository.setTemplate(template);
		final var users = Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(10),
				() -> repository.findAllNoCache(Collections.emptyMap()));
		Assertions.assertTrue(users.isEmpty());
	}

	/**
	 * A server or a proxy dropping the paging response control after the first page: the next page is asked once, never
	 * again.
	 */
	@Test
	void findAllNoCachePagingResponseDropped() throws NamingException, IOException {
		final var repository = new UserLdapRepository();
		repository.setBaseDn("ou=people,dc=sample,dc=com");
		final var template = mock(LdapTemplate.class);
		final var contextSource = mock(org.springframework.ldap.core.ContextSource.class);
		final var context = mock(LdapContext.class);
		when(template.getContextSource()).thenReturn(contextSource);
		when(contextSource.getReadOnlyContext()).thenReturn(context);
		final NamingEnumeration<SearchResult> none = mock();
		when(context.search(any(Name.class), anyString(), any(SearchControls.class))).thenReturn(none);
		when(context.search(anyString(), anyString(), any(SearchControls.class))).thenReturn(none);
		// The first page announces a next one with the cookie "abc", then the control is gone
		final var next = new PagedResultsResponseControl(PagedResultsControl.OID, false,
				new byte[] { 0x30, 0x08, 0x02, 0x01, 0x00, 0x04, 0x03, 'a', 'b', 'c' });
		when(context.getResponseControls()).thenReturn(new Control[] { next }, new Control[0]);
		repository.setTemplate(template);
		final var users = Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(10),
				() -> repository.findAllNoCache(Collections.emptyMap()));
		Assertions.assertTrue(users.isEmpty());
		// The users in two pages, the password presence in one
		Assertions.assertEquals(3, mockingDetails(context).getInvocations().stream()
				.filter(i -> "search".equals(i.getMethod().getName())).count());
	}

	/**
	 * A size limit reached by the server means missing users: the full read fails, it never returns a shorter list.
	 */
	@Test
	void findAllNoCacheSizeLimitExceeded() throws javax.naming.NamingException {
		final var repository = new UserLdapRepository();
		repository.setBaseDn("ou=people,dc=sample,dc=com");
		final var template = mock(LdapTemplate.class);
		final var contextSource = mock(org.springframework.ldap.core.ContextSource.class);
		final var context = mock(javax.naming.ldap.LdapContext.class);
		when(template.getContextSource()).thenReturn(contextSource);
		when(contextSource.getReadOnlyContext()).thenReturn(context);
		when(context.search(any(javax.naming.Name.class), anyString(), any(SearchControls.class)))
				.thenThrow(new javax.naming.SizeLimitExceededException("size limit"));
		when(context.search(anyString(), anyString(), any(SearchControls.class)))
				.thenThrow(new javax.naming.SizeLimitExceededException("size limit"));
		repository.setTemplate(template);
		final Map<String, GroupOrg> groups = Collections.emptyMap();
		Assertions.assertThrows(org.springframework.ldap.SizeLimitExceededException.class, () -> repository.findAllNoCache(groups));
		verify(context).close();
	}

	@Test
	void mapToContext() {
		final var repository = new UserLdapRepository();
		repository.setCustomAttributes(new String[] { "foo" });
		var context = mock(DirContextOperations.class);
		var user = new UserOrg();
		user.setCustomAttributes(Map.of("foo", "bar"));
		repository.mapToContext(user, context);
	}

	@Test
	void findBy() {
		final var repository = new UserLdapRepository();
		final var cacheLdapRepository = mock(CacheLdapRepository.class);
		final var user1 = new UserOrg();
		user1.setMails(List.of("foo@sample.com"));
		user1.setId(TEST_USER);
		final var users = Map.of(TEST_USER, user1);
		when(cacheLdapRepository.getData()).thenReturn(Map.of(AbstractMemCacheRepository.CacheDataType.USER, users));
		repository.setCacheRepository(cacheLdapRepository);
		Assertions.assertEquals(TEST_USER, repository.findBy("mail", "foo@sample.com").getId());
		Assertions.assertNull(repository.findBy("mail", "any"));
		Assertions.assertEquals(TEST_USER, repository.findBy("id", TEST_USER).getId());
	}
}
