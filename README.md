# Orbital Laser (Fabric, Minecraft 26.3)

A Java Edition port of [Stink-O/orbital-laser](https://github.com/Stink-O/orbital-laser) (MIT). The untouched original is in `rust-reference/`.

Ported so far: **Plasma**, **Godly**, **Black Hole**, **Meteor Storm** and **Mothership**, with the original's own strike shader running as a
full-screen pass (`tools/build_shader.py` translates `strike.wgsl`; it needs `naga-cli`).

- `/orbital give` gives the designator. `/orbital plasma|godly|blackhole|meteor|mothership` loads a laser (ops only), or press **R** for the laser wheel.
- Hold right-click on a target to fire. `/orbital stop` cancels.
- The `visual-test` workflow fires each laser in a real client and keeps screenshots.

The other lasers of the original (Downfall onwards) are not ported yet.

## License

MIT, as the original: see `LICENSE` and `NOTICE`.
