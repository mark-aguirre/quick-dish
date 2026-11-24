package ph.quickdish.api.catalog;

/** What {@link ImageInspector} found in an accepted file. */
record InspectedImage(ImageType type, int width, int height) {
}
