"""Use both actual matcher bodies in an isolated 3x3 fixture."""
from pathlib import Path


def ore_test(root, directory, merged=None):
    old = root / "forge/src/main/java/net/minecraftforge/oredict"
    new = merged or root / "eclipse/cauldron/src/main/java/net/minecraftforge/oredict"

    def extract(base, name, start, end):
        text = (base / (name + ".java")).read_text("utf8")
        i = text.index(start)
        return text[i:text.index(end, i) if end else text.rindex("}")]

    text = Path(__file__).with_name("tools").joinpath("OreGridTest.java.in").read_text("utf8")
    for tag, path in (("OLD", old), ("NEW", new)):
        text = text.replace("// " + tag + "_SHAPED", extract(path, "ShapedOreRecipe",
                            "public boolean matches(", "public ShapedOreRecipe setMirrored("))
        text = text.replace("// " + tag + "_LOOSE", extract(path, "ShapelessOreRecipe",
                            "public boolean matches(", "/**"))
    text = text.replace("// MATCH", extract(new, "OreDictionary", "public static boolean itemMatches(",
                        "//Convenience functions"))
    text = text.replace("// CHOICES", extract(new, "OreDictionary", "static final class NutMatch", None))
    dest = Path(directory, "OreGridTest.java")
    dest.write_text(text, encoding="utf8")
    return dest
