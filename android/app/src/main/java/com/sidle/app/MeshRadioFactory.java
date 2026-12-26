package com.sidle.app;

/**
 * Builds the radio for one controller.
 *
 * <p>A factory rather than an instance because {@link BleMesh} needs a callback that is the
 * controller being constructed. Passing the finished radio would mean constructing it with a
 * callback that does not exist yet; passing this one-line factory keeps the wiring honest and
 * lets a test hand back a radio that never touches Bluetooth.
 */
public interface MeshRadioFactory {

    MeshRadio create(BleMesh.Callback callback);
}
