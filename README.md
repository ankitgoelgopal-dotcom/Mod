# Orbital Laser (Fabric, Minecraft 26.3)

A Java Edition port of [Stink-O/orbital-laser](https://github.com/Stink-O/orbital-laser) (MIT). The untouched original is in `rust-reference/`.

Ported so far: the **Plasma**, **Godly** and **Black Hole** lasers, with the original's own strike shader running as a full-screen pass
(`tools/build_shader.py` translates `strike.wgsl`; it needs `naga-cli`). `/orbital give`, then `/orbital plasma`, `/orbital godly` or `/orbital blackhole`,
then hold right-click on a target. `/orbital stop` cancels. The `visual-test` workflow fires each laser in a real client and keeps screenshots.

# Example Mod

## Setup

For setup instructions, please see the [Fabric Documentation page](https://docs.fabricmc.net/develop/getting-started/creating-a-project#setting-up) related to the IDE that you are using.

## License

This template is available under the CC0 license. Feel free to learn from it and incorporate it in your own projects.
