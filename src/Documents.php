<?php

namespace StudyLink\Documents;

use StudyLink\Documents\Events\DocumentPicked;

/**
 * The document viewer and picker bridge.
 *
 * Both calls are fire-and-forget into the native layer, guarded on
 * `nativephp_call` existing — the first-party plugins' guard, which is NOT an
 * on-device test (the Jump polyfill autoloads it on dev machines), so callers
 * reach this class through bindings gated on `nativephp-internal.running` or
 * through a test fake. The picker is asynchronous by nature: its result comes
 * back later as a {@see DocumentPicked} native event, never as a return value.
 */
class Documents
{
    /**
     * Open a local file in the OS document preview.
     *
     * iOS presents a QLPreviewController; Android fires an ACTION_VIEW intent
     * through the app's FileProvider. When $mime is null the native side infers
     * it from the file extension.
     */
    public function open(string $path, ?string $mime = null): void
    {
        if (function_exists('nativephp_call')) {
            nativephp_call('Documents.Open', json_encode([
                'path' => $path,
                'mime' => $mime,
            ]));
        }
    }

    /**
     * Raise the OS document picker.
     *
     * $types is a list of file extensions (pdf, jpg, png). The picked file is
     * copied by the native side into $directory — PHP decides where its own
     * storage lives, native never guesses — and the resulting absolute path
     * arrives in the {@see DocumentPicked} event.
     */
    public function pick(array $types = ['pdf'], ?string $directory = null): void
    {
        if (function_exists('nativephp_call')) {
            nativephp_call('Documents.Pick', json_encode([
                'types' => $types,
                'directory' => $directory ?? storage_path('app/documents'),
            ]));
        }
    }
}
