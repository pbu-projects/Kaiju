package lol.pbu.kaiju.serde;

import io.micronaut.context.annotation.Primary;
import io.micronaut.core.type.Argument;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.Pageable;
import io.micronaut.serde.Encoder;
import io.micronaut.serde.Serializer;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

/**
 * Serializes {@link CursoredPage} responses with their cursor tokens included.
 */
@Primary
@Singleton
public class CursoredPageSerializer implements Serializer<CursoredPage<Object>> {

    private static final Argument<Pageable> PAGEABLE_ARGUMENT = Argument.of(Pageable.class);
    private static final Argument<List<Pageable.Cursor>> CURSORS_ARGUMENT = Argument.listOf(Pageable.Cursor.class);

    @Override
    @SuppressWarnings("unchecked")
    public void serialize(
            Encoder encoder,
            EncoderContext context,
            Argument<? extends CursoredPage<Object>> type,
            CursoredPage<Object> page
    ) throws IOException {
        Encoder objectEncoder = encoder.encodeObject(type);

        objectEncoder.encodeKey("content");
        Argument<Object> itemType = (Argument<Object>) type.getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT);
        Argument<List<Object>> contentType = Argument.listOf(itemType);
        context.findSerializer(contentType)
                .createSpecific(context, contentType)
                .serialize(objectEncoder, context, contentType, page.getContent());

        objectEncoder.encodeKey("pageable");
        context.findSerializer(PAGEABLE_ARGUMENT)
                .createSpecific(context, PAGEABLE_ARGUMENT)
                .serialize(objectEncoder, context, PAGEABLE_ARGUMENT, page.getPageable());

        objectEncoder.encodeKey("pageNumber");
        objectEncoder.encodeInt(page.getPageNumber());

        objectEncoder.encodeKey("offset");
        objectEncoder.encodeLong(page.getOffset());

        objectEncoder.encodeKey("size");
        objectEncoder.encodeInt(page.getSize());

        objectEncoder.encodeKey("empty");
        objectEncoder.encodeBoolean(page.isEmpty());

        objectEncoder.encodeKey("numberOfElements");
        objectEncoder.encodeInt(page.getNumberOfElements());

        objectEncoder.encodeKey("totalSize");
        objectEncoder.encodeLong(page.getTotalSize());

        objectEncoder.encodeKey("totalPages");
        objectEncoder.encodeInt(resolveTotalPages(page));

        objectEncoder.encodeKey("cursors");
        List<Pageable.Cursor> cursors = Objects.requireNonNullElse(page.getCursors(), List.of());
        context.findSerializer(CURSORS_ARGUMENT)
                .createSpecific(context, CURSORS_ARGUMENT)
                .serialize(objectEncoder, context, CURSORS_ARGUMENT, cursors);

        objectEncoder.finishStructure();
    }

    private static int resolveTotalPages(CursoredPage<?> page) {
        if (!page.hasTotalSize()) {
            return -1;
        }
        if (page.getSize() <= 0) {
            return page.getTotalSize() == 0L ? 0 : 1;
        }
        return page.getTotalPages();
    }
}
