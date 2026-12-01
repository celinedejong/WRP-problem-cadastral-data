# WRP solver

This repository contains the code and datasets for my thesis. The thesis is about the Weighted Region Problem. Abstract:

## Abstract Thesis
In this thesis, we compare three discretisation methods for the Weighted Region Problem: Grid-based, Boundary-Sampling-based, and Triangulation-based algorithms. We use Dutch cadastral data to compare the route cost and computation time when planning underground cable routes. The Triangulation graphs produce routes with costs similar to the Faces (sampling-based) method and require less construction and query time. The Grid-based method generally produces more expensive routes and has relatively large construction and query times. 

We also considered contraction hierarchies for weighted region problem graphs. The literature shows that Contraction Hierarchies are effective on road maps. We implemented Contraction Hierarchies on the graphs constructed with the Triangulation method. Contraction hierarchies substantially reduced the median query time in our experiments. However, building the hierarchy required significant preprocessing time. Contraction hierarchies are therefore most useful for use cases where many queries are run on the same weighted graph. 

## Instructions on running the code

### Run directly from VS Code

1. Install JDK 21 or newer and the **Extension Pack for Java**.
2. Open the `wrp-solver` folder containing `pom.xml`. Wait for VS Code to import the Maven project.
3. Open **Run and Debug** (`Ctrl+Shift+D`), pick a configuration below, then press `Ctrl+F5`. This runs Java directly, without a PowerShell script.

| Configuration | When to use it |
| --- | --- |
| **WRP: single route** | For one source and destination. Choose a region and graph, then enter the four coordinates. |
| **WRP: full five-dataset experiment** | Prepares and benchmarks all five regions, including the grids. |
| **WRP: prepare one graph for benchmarking** | Builds one graph and prepares the pairs for its region. |
| **WRP: benchmark one prepared graph** | Runs the saved pairs and writes one Excel workbook. Choose the same region and graph as in the preparation step. |


Import `pom.xml` as a Maven project. Set the working directory to the folder containing `pom.xml`.

- **Full experiment** — run `com.graduation.experiment.FullExperiment`.
- **One route** — run `com.graduation.experiment.SingleQuery`. For the example route, paste the following into the program arguments field.

```text
--region test1 --graph tri_t3_max400_min50_normal --source-x 160444.19 --source-y 375169.031 --destination-x 160100.35 --destination-y 374412.226
```

### Run option 2: with PowerShell

Open a terminal in the folder containing `pom.xml`. The scripts use JDK 21 or newer and Apache Maven. Check both with

```powershell
java -version
mvn -version
```

The first build downloads the Maven dependencies. If PowerShell says “running scripts is disabled”, you can do the following.

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy RemoteSigned
```

#### Full experiment

```powershell
.\run-full-experiment.ps1
```

- Builds the Java code once. For each region (`test1` to `test5`), prepares the graphs and runs the saved overlap pairs on each available graph.
- One combined excel file and individual graph workbooks per region, under `Data/<region>/results/`. Some hierarchies are skipped because they are over the limit, the run then continues
- Each stage runs in a new Java process. Default heap limit of 8 GB, up to four workers for hierarchy preparation. To change these in PowerShell, add e.g. `-HeapGb 12 -ChThreads 2`.
- First run creates the graphs. Later runs reuse verified maps and graphs and write new benchmark results.

#### Single route

```powershell
.\run-graph.ps1 -Query -Region test1 -Graph tri_t3_max400_min50_normal -Source 160444.19,375169.031 -Destination 160100.35,374412.226
```

The VS Code **single route** option and the command above both work on a fresh checkout. You can run either one before running any experiments.

- **Coordinates** — easting, northing in Dutch RD New (EPSG:28992), in metres. Check `Data/<region>/spatial_input/boundary.json` in the map of the required dataset for the region bounds.
- **First query** — prepares the maps from the region’s spatial inputs and builds the chosen graph. A contraction hierarchy also needs its base graph, which the solver builds automatically.
- **Later queries** — load the verified graph from `Data/<region>/experiments/experiment_terrain_v2/graphs/`. In PowerShell, add `-SkipBuild` after a successful build to skip Java compilation.
- **Result** — the last terminal line is JSON. It gives the graph, routing algorithm (Dijkstra or CH), snapped source and destination, reachability, weighted routing cost and route coordinates in travel order. For an unreachable destination, the cost is `null` and the path is empty.

#### Which graph?

Choose a region from `test1` to `test5` and enter a graph ID. For example:

| Graph | ID |
| --- | --- |
| Connected faces | `faces_t3_max400_min50_normal` |
| Triangulated | `tri_t3_max400_min50_normal` |
| Contraction hierarchy on the triangulated graph | `ch_t3_max400_min50_normal` |
| Grid | `grid_5m`, `grid_10m` |
| Cone hierarchy | `ch_cone32_t3_max200_min25_normal`, `ch_cone64_t3_max200_min25_normal` |

The parameters are as follows: `t` is the simplification tolerance. `max` and `min` give the maximum and minimum spacing.

For other IDs used in the thesis, look in `appendix/graph-metadata/<region>/experiments/experiment_terrain_v2/graphs/`. Use the filename without `.json`.

### Benchmark one graph

To prepare a graph ahead of time:

```powershell
.\run-graph.ps1 -Prepare -Region test1 -Graph tri_t3_max400_min50_normal
```

For a quick timing check, run five saved pairs once each. This command prepares the graph and pairs if needed and writes one Excel workbook.

```powershell
.\run-graph.ps1 -Benchmark -Region test1 -Graph tri_t3_max400_min50_normal -PairLimit 5 -Repeats 1 -Warmup 0
```

- For the standard settings, leave out `-PairLimit`, `-Repeats` and `-Warmup`.
- The single-graph benchmark uses 1,000 pairs from the tolerance-5 map. The full experiment uses the overlap pairs shared across tolerances.
- For cone routing, benchmark the `ch_cone` hierarchy. Its `tri_cone` base also supports single routes.


## AI Statement
While writing the code, I used AI as a supporting tool in the following ways:
- Generating small pieces of code. These were thoroughly checked. In the code, I indicated
which parts were written by AI in comments. The AI tools I used here were Copilot and
GPT. These parts of the code were for data analysis, storing the computed graphs, and
preprocessing data.
- Adding comments in the code. I also reviewed and updated these comments as needed.
Refactoring code to improve readability.
- Using Copilot to help identify the causes of errors in my code and suggest fixes.
Adding error and print messages to help me identify what goes wrong during debugging
and how far a run is.


## Repository contents

| Folder | Contents |
| --- | --- |
| `src/main/java/com/graduation/graph` and `model` | Graph construction, routing, hierarchies and terrain weights |
| `src/main/java/com/graduation/preprocessing` | Spatial layers and simplification |
| `src/main/java/com/graduation/experiment` | Graph preparation, grids, queries, benchmarks and Excel output |
| `Data/test1` through `Data/test5` | Eight input layers per region, clipping boundaries, original random and overlap pairs, input hashes, source PDOK (pdok.nl) |
| `analysis` | Python scripts and requirements for the data analysis of my Thesis |
| `src/test` | Solver and experiment tests from the graduation project (Note: generated by AI) |

Run the Java tests with `mvn test`. Known failures in the imported suite include synthetic experiment fixtures, a graph-builder spacing test and a terrain-weight expectation. Note these tests are AI generated tests.
