<?php

namespace StudyLink\Documents\Events;

use Illuminate\Foundation\Events\Dispatchable;
use Illuminate\Queue\SerializesModels;

/**
 * The picker's answer, in the same shape as Camera's MediaSelected so the
 * Livewire idiom the app already uses for captures transfers verbatim.
 *
 * One event for every outcome — picked, cancelled, failed — because a
 * component listening for a pick needs exactly one handler either way.
 * Each entry in $files is ['path' => ..., 'name' => ..., 'mime' => ...],
 * where path is inside the app's own storage (the native side copies the
 * pick there before dispatching; a content:// URI never reaches PHP).
 */
class DocumentPicked
{
    use Dispatchable, SerializesModels;

    public function __construct(
        public bool $success,
        public array $files = [],
        public int $count = 0,
        public ?string $error = null,
        public bool $cancelled = false,
    ) {}
}
