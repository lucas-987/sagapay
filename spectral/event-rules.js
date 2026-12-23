/*
 * The names of the events (ADR 0033).
 */
import { aas3_0 } from '@stoplight/spectral-formats';
import { pattern } from '@stoplight/spectral-functions';
import { isTerm, wordsOf } from './vocabulary.js';

export const eventRules = (vocabulary) => {
  const listEventTermViolations = (event) => {
    if (!isTerm(wordsOf(event).slice(0, -1).join(''), vocabulary.allTerms)) {
      return [{ message: `the event "${event}" must be a business term and a participle` }];
    }
    return [];
  };

  const listEventPayloadViolations = (message, _options, context) => {
    const event = context.path.at(-1);
    const data = `#/components/schemas/${event}Data`;
    const parts = message.payload?.allOf ?? [message.payload];
    if (!parts.some((part) => part?.properties?.data?.$ref === data)) {
      return [{ message: `the data of "${event}" must be ${data}` }];
    }
    return [];
  };

  // The name and the data of an event are checked on the component.
  const listChannelMessageViolations = (message, _options, context) => {
    const component = `#/components/messages/${context.path.at(-1)}`;
    if (message.$ref !== component) {
      return [{ message: `the channel message must be a $ref to ${component}` }];
    }
    return [];
  };

  return {
    'event-name-term': {
      message: '{{error}}',
      severity: 'error',
      formats: [aas3_0],
      given: '$.components.messages',
      then: { field: '@key', function: listEventTermViolations },
    },
    'event-name-participle': {
      message: `the event "{{property}}" must end with one of ${vocabulary.eventParticiples.join(', ')}`,
      severity: 'error',
      formats: [aas3_0],
      given: '$.components.messages',
      then: {
        field: '@key',
        function: pattern,
        functionOptions: { match: `^[A-Z][A-Za-z]*(${vocabulary.eventParticiples.join('|')})$` },
      },
    },
    'event-message-component': {
      message: '{{error}}',
      severity: 'error',
      formats: [aas3_0],
      resolved: false,
      given: ['$.channels[*].messages[*]', '$.components.channels[*].messages[*]'],
      then: { function: listChannelMessageViolations },
    },
    'event-payload-data': {
      message: '{{error}}',
      severity: 'error',
      formats: [aas3_0],
      resolved: false,
      given: '$.components.messages[*]',
      then: { function: listEventPayloadViolations },
    },
  };
};
