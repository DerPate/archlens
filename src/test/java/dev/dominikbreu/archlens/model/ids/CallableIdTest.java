package dev.dominikbreu.archlens.model.ids;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class CallableIdTest {

    @Test
    void readsLikeTheDeclaration() {
        assertThat(CallableId.of("shop", "com.x.Pricing", null, "price", List.of("java.lang.String", "int"))
                        .serialize())
                .isEqualTo("shop|com.x.Pricing#price(java.lang.String,int)");
        assertThat(CallableId.of("shop", "app.Text.kt", "kotlin.String", "shout", List.of())
                        .serialize())
                .isEqualTo("shop|app.Text.kt#(kotlin.String).shout()");
    }

    @Test
    void everyPartDistinguishes() {
        List<CallableId> ids = List.of(
                CallableId.of("a", "O", null, "f", List.of()),
                CallableId.of("b", "O", null, "f", List.of()),
                CallableId.of("a", "P", null, "f", List.of()),
                CallableId.of("a", "O", null, "g", List.of()),
                CallableId.of("a", "O", "R", "f", List.of()),
                CallableId.of("a", "O", null, "f", List.of("int")),
                CallableId.of("a", "O", null, CallableId.CONSTRUCTOR, List.of()));

        assertThat(ids).doesNotHaveDuplicates();
    }

    /** Kotlin allows almost any character in a quoted name. */
    @Test
    void delimitersInNamesCannotForgeAnotherIdentity() {
        assertThat(CallableId.of("a", "O", null, "f(int),g", List.of()))
                .isNotEqualTo(CallableId.of("a", "O", null, "f", List.of("int),g")));
        assertThat(CallableId.of("a", "O", null, "x)", List.of("int")).serialize())
                .isEqualTo("a|O#x%29(int)");
        assertThat(CallableId.of("a|b", "O", null, "f", List.of()))
                .isNotEqualTo(CallableId.of("a", "b|O", null, "f", List.of()));
    }

    @Test
    void methodsMatchByIdentityWhenBothAreKnownAndByNameOtherwise() {
        ComponentId pricing = ComponentId.of("com.x.Pricing");
        CallableId byName = CallableId.of("shop", "com.x.Pricing", null, "price", List.of("java.lang.String"));
        CallableId byId = CallableId.of("shop", "com.x.Pricing", null, "price", List.of("int"));
        MethodRef text = new MethodRef(pricing, "price", byName);

        assertThat(text.mayBe(byName)).isTrue();
        assertThat(text.mayBe(byId)).isFalse();
        assertThat(text.mayBe(null)).isTrue();
        assertThat(MethodRef.of(pricing, "price").mayBe(byId)).isTrue();
    }
}
