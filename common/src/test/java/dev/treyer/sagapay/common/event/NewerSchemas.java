package dev.treyer.sagapay.common.event;

import org.apache.avro.Schema;

import java.util.ArrayList;
import java.util.List;

/** The schema a later version of a record would publish, built from the schema of today. */
final class NewerSchemas {

    private NewerSchemas() {}

    static Schema withFirstField(Schema record, Schema.Field added) {
        List<Schema.Field> fields = new ArrayList<>(List.of(added));
        record.getFields().forEach(field -> fields.add(new Schema.Field(field, field.schema())));
        return recordOf(record, fields);
    }

    /**
     * {@code fieldName} holds the enum that gains the symbol, alone, in a union or as the items of an
     * array.
     */
    static Schema withSymbol(Schema record, String fieldName, String symbol) {
        return recordOf(
                record,
                record.getFields().stream()
                        .map(field -> new Schema.Field(
                                field,
                                field.name().equals(fieldName) ? withSymbol(field.schema(), symbol) : field.schema()))
                        .toList());
    }

    private static Schema withSymbol(Schema schema, String symbol) {
        return switch (schema.getType()) {
            case ENUM -> {
                List<String> symbols = new ArrayList<>(schema.getEnumSymbols());
                symbols.add(symbol);
                yield Schema.createEnum(
                        schema.getName(), schema.getDoc(), schema.getNamespace(), symbols, schema.getEnumDefault());
            }
            case ARRAY -> Schema.createArray(withSymbol(schema.getElementType(), symbol));
            case UNION ->
                Schema.createUnion(schema.getTypes().stream()
                        .map(type -> withSymbol(type, symbol))
                        .toList());
            default -> schema;
        };
    }

    private static Schema recordOf(Schema published, List<Schema.Field> fields) {
        Schema newer =
                Schema.createRecord(published.getName(), published.getDoc(), published.getNamespace(), false, fields);
        newer.addAllProps(published);
        return newer;
    }
}
