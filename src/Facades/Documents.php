<?php

namespace StudyLink\Documents\Facades;

use Illuminate\Support\Facades\Facade;

/**
 * @method static void open(string $path, ?string $mime = null)
 * @method static void pick(array $types = ['pdf'], ?string $directory = null)
 *
 * @see \StudyLink\Documents\Documents
 */
class Documents extends Facade
{
    protected static function getFacadeAccessor(): string
    {
        return \StudyLink\Documents\Documents::class;
    }
}
