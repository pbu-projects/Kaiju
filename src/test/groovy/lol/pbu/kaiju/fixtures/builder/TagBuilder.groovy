package lol.pbu.kaiju.fixtures.builder

import lol.pbu.kaiju.tag.Tag
import lol.pbu.kaiju.tag.TagRepository

import java.util.UUID

class TagBuilder {

    private final TagRepository tagRepository
    private final KaijuDataBuilder dataBuilder

    private UUID id
    private String name

    TagBuilder(TagRepository tagRepository, KaijuDataBuilder dataBuilder = null) {
        this.tagRepository = tagRepository
        this.dataBuilder = dataBuilder
    }

    TagBuilder withName(String name) {
        this.name = name
        return this
    }

    TagBuilder withId(UUID id) {
        this.id = id
        return this
    }

    Tag build() {
        String tagName = name ?: "tag-${UUID.randomUUID().toString().substring(0, 8)}"
        return new Tag(id, tagName)
    }

    Tag persist() {
        assert tagRepository != null : "Cannot persist tag without a TagRepository"
        Tag saved = tagRepository.save(build())
        dataBuilder?.trackTag(saved.id())
        return saved
    }
}
