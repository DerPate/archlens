package dev.dominikbreu.archlens.extractor;

import static org.assertj.core.api.Assertions.assertThat;

import dev.dominikbreu.archlens.model.CallEdge.Execution;
import dev.dominikbreu.archlens.model.EntrypointType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ComposeLibraryTest {
    @ParameterizedTest
    @CsvSource({
        "Button, onClick, Button.onClick",
        "clickable, {}, clickable",
        "clickable, onClick, clickable",
        "combinedClickable, onLongClick, combinedClickable.onLongClick",
        "onPreviewKeyEvent, onPreviewKeyEvent, onPreviewKeyEvent",
        "KeyboardActions, onDone, KeyboardActions.onDone",
    })
    void namesWhatTheUserDoes(String function, String parameter, String event) {
        assertThat(ComposeLibrary.trigger(function, parameter))
                .isEqualTo(new Trigger(EntrypointType.UI_EVENT, event, null));
        assertThat(ComposeLibrary.execution(function, parameter)).isEqualTo(Execution.REGISTERED);
    }

    @ParameterizedTest
    @CsvSource({
        "Column, {}, COMPOSED",
        "Button, content, COMPOSED",
        "Canvas, onDraw, COMPOSED",
        "items, itemContent, COMPOSED",
        "LaunchedEffect, block, LAUNCHED",
        "derivedStateOf, calculation, DEFERRED",
        "onDispose, onDisposeEffect, REGISTERED",
        "withFrameNanos, onFrame, REGISTERED",
        "remember, calculation, ",
        // A function that is neither named nor written behind the call may be anything.
        "Button, , REGISTERED",
    })
    void otherFunctionsAreNoEvents(String function, String parameter, Execution execution) {
        assertThat(ComposeLibrary.trigger(function, parameter)).isNull();
        assertThat(ComposeLibrary.execution(function, parameter)).isEqualTo(execution);
    }

    @Test
    void contentOfAWindowIsARoot() {
        assertThat(ComposeLibrary.trigger("application", "{}"))
                .isEqualTo(new Trigger(EntrypointType.UI_ROOT, "application", null));
        assertThat(ComposeLibrary.execution("application", "{}")).isEqualTo(Execution.COMPOSED);
        assertThat(ComposeLibrary.owns("androidx.compose.ui.window")).isTrue();
        assertThat(ComposeLibrary.owns("androidx.composer")).isFalse();
    }
}
