#!/usr/bin/env python3
"""Builds the fork's strength-trainer exercise library from two open datasets.

Fork-only. Run by hand when the library needs rebuilding; the app only reads its output.

Sources
  Free Exercise DB (https://github.com/yuhonas/free-exercise-db), released into the public domain
    under the Unlicense: names, muscles, equipment, instructions and the two photos per exercise.
  MoveKit Open Exercise Database (https://movekit-dev.github.io/exercise-database/), metadata
    licensed CC BY 4.0: whether an exercise works one side at a time, and its energy cost (MET),
    for exercises whose names match.

Usage
  build_strength_library.py FREE_JSON MOVEKIT_JSON PHOTO_DIR OUT_DIR [--list]
    PHOTO_DIR holds Free Exercise DB's exercises/ folder (downloaded as needed by --fetch).
"""
import json
import os
import re
import sys
import urllib.request

PHOTO_BASE = "https://raw.githubusercontent.com/yuhonas/free-exercise-db/main/exercises/"
PER_GROUP = 4  # exercises kept per movement slot and equipment group
PHOTO_WIDTH = 480
PHOTO_QUALITY = 62

ALLOWED_EQUIPMENT = {"body only", "dumbbell", "kettlebells", "barbell", "cable", "machine", "e-z curl bar"}
# Lifts that need a spotter, special kit, or more skill than "some experience" covers.
SKIP_WORDS = [
    "band", "chain", "board", "pin press", "anderson", "zercher", "sled", "smith", "clean", "snatch", "jerk",
    "behind the neck", "behind-the-neck", "neck press", "guillotine", "isometric", "plyo", "jump", "kneeling squat",
    "speed", "rack pull", "deficit", "one-arm side deadlift", "sumo", "bosu", "partner", "towel", "landmine",
    "drag", "cuban", "scott", "see-saw", "around the world", "windmill", "turkish", "bottoms-up", "bottoms up",
    "two-arm kettlebell military", "figure 8", "pass between", "advanced", "pistol", "handstand", "muscle up",
    "one arm chin", "one-arm chin", "weighted", "gironda", "v-bar", "rocky", "kipping", "side to side", "jefferson",
    "hack squat", "frankenstein", "overhead squat", "front squat (clean grip)", "rope", "standing barbell press behind",
    "decline", "close-grip", "reverse grip", "reverse-grip", "wide-grip barbell bench", "wide grip", "medium grip",
    "elevated", "single leg push", "on ball", "exercise ball", "physioball", "stability", "bradford", "floor press with",
    "pullover", "press sit-up", "otis", "janda", "gorilla", "suitcase", "alternating floor", "extended range",
    "one-arm kettlebell", "double kettlebell", "two-arm kettlebell", "alternating kettlebell", "kettlebell hang",
    "open palm", "- with", "lying face", "external rotation", "internal rotation", "upright", "shrug", "wrist", "finger",
    "palms", "neck", "calf raise on a dumbbell", "donkey", "rocking", "balance board", "tate", "incline push-up",
    "spell caster", "judo", "lunge sprint", "chair squat", "plate movers", "incline shoulder raise", "anti-gravity",
    "pirate", "clock push", "side plank", "body tricep", "body-up", "bodyweight flyes", "straight raises",
    "raise over head", "rollout from bench", "seated barbell twist", "leg-over", "thruster", "kneeling", "shotgun",
    "long bar", "straight bar bench", "palm-in", "hyperextensions with no", "lying one-arm", "one-arm incline",
    "with a twist", "barbell side bend", "front squats with two", "high cable curls", "spider", "leverage iso",
    "seated calf raise" + " x",
]

# Staples that should lead their group when present.
PREFER = {
    "pushups", "push-ups with feet elevated", "dumbbell floor press", "dumbbell bench press", "incline dumbbell press",
    "barbell bench press - medium grip", "barbell incline bench press - medium grip", "machine bench press",
    "dumbbell shoulder press", "arnold dumbbell press", "barbell shoulder press", "machine shoulder (military) press",
    "pullups", "chin-up", "wide-grip lat pulldown", "close-grip front lat pulldown", "bent over two-dumbbell row",
    "one-arm dumbbell row", "bent over barbell row", "seated cable rows", "goblet squat", "dumbbell squat",
    "barbell squat", "leg press", "bodyweight squat", "dumbbell lunges", "dumbbell rear lunge",
    "split squat with dumbbells", "bodyweight walking lunge", "romanian deadlift", "barbell deadlift",
    "stiff-legged dumbbell deadlift", "one-arm kettlebell swings", "single leg glute bridge", "butt lift (bridge)",
    "plank", "reverse crunch", "russian twist", "side bridge", "dead bug", "cable crunch", "pallof press",
    "side lateral raise", "face pull", "hammer curls", "dumbbell bicep curl", "barbell curl",
    "standing dumbbell triceps extension", "triceps pushdown", "push-ups - close triceps position",
    "seated leg curl", "lying leg curls", "leg extensions", "standing calf raises", "standing dumbbell calf raise",
    "hanging leg raise", "dips - chest version", "dips - triceps version", "barbell hip thrust", "dumbbell flyes",
}
PREFER_EXEMPT = {"barbell bench press - medium grip", "barbell incline bench press - medium grip",
                 "one-arm kettlebell swings", "push-ups - close triceps position"}

MUSCLE_NAMES = {
    "abdominals": "Abs", "abductors": "Outer hips", "adductors": "Inner thighs", "biceps": "Biceps",
    "calves": "Calves", "chest": "Chest", "forearms": "Forearms", "glutes": "Glutes", "hamstrings": "Hamstrings",
    "lats": "Lats", "lower back": "Lower back", "middle back": "Upper back", "neck": "Neck",
    "quadriceps": "Quads", "shoulders": "Shoulders", "traps": "Traps", "triceps": "Triceps",
}


def norm(text):
    return re.sub(r"[^a-z0-9]+", " ", text.lower()).strip()


def needs(entry):
    """What the exercise cannot be done without."""
    name = entry["name"].lower()
    text = " ".join(entry["instructions"]).lower()
    kit = set()
    equipment = entry["equipment"]
    if equipment == "dumbbell":
        kit.add("DUMBBELL")
    elif equipment == "kettlebells":
        kit.add("KETTLEBELL")
    elif equipment in ("barbell", "e-z curl bar"):
        kit.add("BARBELL")
    elif equipment == "cable":
        kit.add("CABLE")
    elif equipment == "machine":
        kit.add("MACHINE")
    if re.search(r"pull-?up|pullup|chin-?up|chin up|hanging", name):
        kit.add("PULLUP_BAR")
    if "dip" in name and "bench" not in name:
        kit.add("DIP_BARS")
    if "bench" in name or re.search(r"\b(flat|incline|decline|preacher|a|the|on an?) bench\b", text) or "preacher" in name:
        kit.add("BENCH")
    if not kit:
        kit.add("NONE")
    return kit


def slot(entry):
    name = entry["name"].lower()
    muscle = entry["primaryMuscles"][0] if entry["primaryMuscles"] else ""
    compound = entry["mechanic"] == "compound"
    force = entry["force"]
    if muscle == "chest":
        return "CHEST_FLY" if "fly" in name or "crossover" in name or "butterfly" in name else "PUSH_HORIZONTAL"
    if muscle == "shoulders":
        if force == "push" and ("press" in name or compound):
            return "PUSH_VERTICAL"
        if "raise" in name or "fly" in name or "lateral" in name or "face pull" in name:
            return "SHOULDER_RAISE"
        return None
    if muscle in ("lats", "middle back"):
        if re.search(r"pull-?up|pullup|chin|pulldown|pull-down|pull down", name):
            return "PULL_VERTICAL"
        if "row" in name:
            return "PULL_HORIZONTAL"
        return None
    if muscle == "quadriceps":
        if re.search(r"lunge|split squat|step", name):
            return "LUNGE"
        if "extension" in name:
            return "QUAD_ISOLATION"
        if "squat" in name or "leg press" in name:
            return "SQUAT"
        return None
    if muscle in ("hamstrings", "glutes", "lower back"):
        if "curl" in name:
            return "HAMSTRING_ISOLATION"
        if re.search(r"deadlift|bridge|thrust|swing|good morning|hyperextension|pull through|kickback", name):
            return "HINGE"
        return None
    if muscle == "abdominals":
        return "CORE"
    if muscle == "biceps":
        return "BICEPS" if "curl" in name else None
    if muscle == "triceps":
        if re.search(r"dip|push-?up|floor press", name):
            return "PUSH_HORIZONTAL"
        return "TRICEPS"
    if muscle == "calves":
        return "CALVES"
    return None


def group(kit):
    for key in ("MACHINE", "CABLE", "BARBELL", "PULLUP_BAR", "DIP_BARS", "KETTLEBELL", "DUMBBELL"):
        if key in kit:
            return key
    return "BENCH" if "BENCH" in kit else "NONE"


def load(free_path, movekit_path):
    free = json.load(open(free_path))
    movekit = json.load(open(movekit_path))["exercises"]
    by_name = {}
    for item in movekit:
        for name in [item["name"]] + (item.get("aliases") or []):
            by_name.setdefault(norm(name), item)
    chosen = {}
    for entry in free:
        if entry["category"] != "strength" or entry["level"] == "expert" or len(entry["images"]) < 2:
            continue
        if entry["equipment"] not in ALLOWED_EQUIPMENT:
            continue
        lowered = entry["name"].lower()
        if lowered not in PREFER_EXEMPT and any(word in lowered for word in SKIP_WORDS):
            continue
        where = slot(entry)
        if where is None:
            continue
        kit = needs(entry)
        match = by_name.get(norm(entry["name"]))
        score = (20 if lowered in PREFER else 0) + (4 if match else 0) + (1 if entry["level"] == "beginner" else 0) - 0.25 * len(lowered.split())
        if entry["mechanic"] == "compound" and where in ("PUSH_HORIZONTAL", "PUSH_VERTICAL", "PULL_VERTICAL", "PULL_HORIZONTAL", "SQUAT", "LUNGE", "HINGE"):
            score += 1
        chosen.setdefault((where, group(kit)), []).append((score, entry, kit, match))
    out = []
    for key in sorted(chosen):
        ranked = sorted(chosen[key], key=lambda item: (-item[0], item[1]["name"]))[:PER_GROUP]
        for rank, (score, entry, kit, match) in enumerate(ranked):
            out.append({
                "id": entry["id"],
                "name": entry["name"],
                "slot": key[0],
                "needs": sorted(kit),
                "rank": rank,
                "level": entry["level"],
                "compound": entry["mechanic"] == "compound",
                "oneSided": bool(match and match.get("isUnilateral")) or bool(re.search(r"one[- ]arm|single[- ]arm|one[- ]leg|single[- ]leg|alternat|lunge|concentration|split squat|step up|kickback|side bend|side bridge", entry["name"].lower())),
                "met": match.get("met") if match else None,
                "muscles": [MUSCLE_NAMES.get(m, m.title()) for m in entry["primaryMuscles"]],
                "alsoWorks": [MUSCLE_NAMES.get(m, m.title()) for m in entry["secondaryMuscles"]],
                "steps": [step.strip() for step in entry["instructions"] if step.strip()],
                "photos": entry["images"],
            })
    return out


def main():
    free_path, movekit_path, photo_dir, out_dir = sys.argv[1:5]
    library = load(free_path, movekit_path)
    if "--list" in sys.argv:
        current = None
        for item in library:
            key = (item["slot"], group(set(item["needs"])))
            if key != current:
                print("\n%s / %s" % key)
                current = key
            print("   %-46s %s%s" % (item["name"], ",".join(item["needs"]), " (one side)" if item["oneSided"] else ""))
        print("\n%d exercises" % len(library))
        return
    from PIL import Image
    os.makedirs(os.path.join(out_dir, "photos"), exist_ok=True)
    for item in library:
        names = []
        for index, relative in enumerate(item["photos"][:2]):
            source = os.path.join(photo_dir, relative)
            if not os.path.exists(source):
                os.makedirs(os.path.dirname(source), exist_ok=True)
                urllib.request.urlretrieve(PHOTO_BASE + relative, source)
            name = "%s_%d.jpg" % (item["id"], index)
            picture = Image.open(source).convert("RGB")
            height = round(picture.height * PHOTO_WIDTH / picture.width)
            picture.resize((PHOTO_WIDTH, height), Image.LANCZOS).save(
                os.path.join(out_dir, "photos", name), "JPEG", quality=PHOTO_QUALITY, optimize=True)
            names.append(name)
        item["photos"] = names
    with open(os.path.join(out_dir, "exercises.json"), "w") as handle:
        json.dump({"exercises": library}, handle, ensure_ascii=False, separators=(",", ":"))
    print("%d exercises written" % len(library))


if __name__ == "__main__":
    main()
