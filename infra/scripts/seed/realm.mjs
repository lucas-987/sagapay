import { ManifestError, passwordVariableName } from './manifest.mjs';

const EMAIL_DOMAIN = 'sagapay.local';

const mapIdentityToRealmUser = (identity) => {
  const [firstName, ...otherNames] = identity.displayName.split(' ');
  return {
    id: identity.id,
    username: identity.handle,
    enabled: true,
    emailVerified: true,
    firstName,
    ...(otherNames.length > 0 && { lastName: otherNames.join(' ') }),
    email: `${identity.handle}@${EMAIL_DOMAIN}`,
    credentials: [{ type: 'password', value: `\${${passwordVariableName(identity.handle)}}`, temporary: false }],
  };
};

export const generateRealm = (base, identities) => {
  if (!Array.isArray(base.users) || base.users.length > 0) {
    throw new ManifestError('the base realm must hold an empty "users" list: its users come from the manifest');
  }
  return { ...base, users: identities.filter((identity) => identity.login).map(mapIdentityToRealmUser) };
};

export const renderPasswordEnvironment = (identities, getPassword) =>
  identities
    .filter((identity) => identity.login)
    .map((identity) => `${passwordVariableName(identity.handle)}=${getPassword(identity.handle)}\n`)
    .join('');

export const parsePasswordEnvironment = (text, identities) => {
  const values = new Map(
    text
      .split('\n')
      .filter((line) => line.includes('='))
      .map((line) => [line.slice(0, line.indexOf('=')), line.slice(line.indexOf('=') + 1)]),
  );
  return Object.fromEntries(
    identities
      .filter((identity) => identity.login)
      .map((identity) => {
        const variable = passwordVariableName(identity.handle);
        if (!values.has(variable)) {
          throw new ManifestError(`the password environment holds no ${variable}`);
        }
        return [identity.handle, values.get(variable)];
      }),
  );
};
