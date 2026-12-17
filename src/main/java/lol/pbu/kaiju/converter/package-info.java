/**
 * Database helpers that translate JSON text and map shapes to and from PostgreSQL columns.
 * Table record fields and map query parameters attach the shape converters with @TypeDef so
 * Micronaut Data translates them during reads and writes. JsonbAttributeConverter offers JSONB
 * text conversion when needed.
 */
package lol.pbu.kaiju.converter;
