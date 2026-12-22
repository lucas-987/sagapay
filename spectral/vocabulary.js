/*
 * The words the names are judged against, read from the naming-vocabulary.yaml of each module,
 * from the root of the repository. A verb is shared by every service when it only reads.
 */
import { parseWithPointers } from '@stoplight/yaml';
import { readFileSync } from 'node:fs';

const PASCAL_CASE = /^([A-Z][a-z]+)+$/;

const CAMEL_CASE = /^[a-z][A-Za-z]*$/;

// Throws on a file it cannot use, so that the lint stops instead of judging names without it.
const openVocabulary = (module) => {
  const file = `${module}/naming-vocabulary.yaml`;
  const { data, diagnostics } = parseWithPointers(readFileSync(file, 'utf8'));
  return (key, shape, { mayBeEmpty = false } = {}) => {
    const words = data?.[key];
    const isWord = (word) => typeof word === 'string' && shape.test(word);
    const isUsable =
      Array.isArray(words) && (mayBeEmpty || words.length > 0) && words.every(isWord);
    if (diagnostics.length || !isUsable) {
      const casing = shape === PASCAL_CASE ? 'PascalCase' : 'camelCase';
      throw new Error(`${file} must hold "${key}: [...]", a list of ${casing} words`);
    }
    return words;
  };
};

export const wordsOf = (name) => name.match(/[A-Z]+(?![a-z])|[A-Z]?[a-z]+|\d+/g) ?? [];

const pluralOf = (term) => (/[^aeiou]y$/.test(term) ? `${term.slice(0, -1)}ies` : `${term}s`);

export const isTerm = (word, terms) =>
  terms.some((term) => word === term || word === pluralOf(term));

export const readVocabulary = (modules) => {
  const common = openVocabulary('common');
  const readingVerbs = common('readingVerbs', CAMEL_CASE);
  const services = modules.map(({ module, protoPackage }) => {
    const vocabulary = openVocabulary(module);
    return {
      module,
      protoPackage,
      terms: vocabulary('terms', PASCAL_CASE),
      // A service that only reads has none.
      commandVerbs: vocabulary('commandVerbs', CAMEL_CASE, { mayBeEmpty: true }),
    };
  });

  return {
    eventParticiples: common('eventParticiples', PASCAL_CASE),
    // An event can relay a fact another service owns, so its term may come from any service.
    allTerms: services.flatMap(({ terms }) => terms),
    serviceOfDocument: (source) => services.find(({ module }) => source.includes(`/${module}/`)),
    serviceOfPackage: (protoPackage) =>
      services.find((service) => protoPackage.startsWith(`${service.protoPackage}.`)),
    verbsOf: (service) => [...readingVerbs, ...(service?.commandVerbs ?? [])],
    // The object is what follows the verb; a term is matched on whole words of it.
    actsOnATermOf: (name, service) => {
      const terms = service?.terms ?? [];
      const object = wordsOf(name).slice(1);
      return object.some((_, start) =>
        object
          .slice(start)
          .some((_, more) => isTerm(object.slice(start, start + more + 1).join(''), terms)),
      );
    },
  };
};
