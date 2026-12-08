# Introduction

This repository is for experiments about AINDD and IncAINDD. You can find out more about AINDD and IncAINDD [here](https://github.com/Inc-AINDD/Batch-Inc_AINDD)

# AINDD

We compare AINDD with `A-DeMarchi`, `A-SPIDER`, `BINDER`, and `SPIND` in our experiments. Their source code is available at the following links:

- `A-DeMarchi`, `A-SPIDER`, and `BINDER`: [Comparison algorithms](https://github.com/A-IND/AINDD-Exp/tree/main/ComparisonAlgorithms)
- `SPIND`: [Official repository](https://github.com/Jakob-L-M/spind/tree/main)

# IncAINDD

We compare IncAINDD with the exact incremental IND discovery method proposed by Shaabani and Meinel in *Incrementally updating unary inclusion dependencies in dynamic data* (2019). Since we could not find publicly available source code for this method, we independently implemented it based on the paper and refer to our implementation as `IncExact`.

Our implementation is available in the [IncExact folder](https://github.com/Inc-AINDD/IncAINDD-Exp/tree/main/IncExact) of this repository.

# Datasets
The datasets used in our original experiments are available at [AINDD-Exp](https://github.com/A-IND/AINDD-Exp).

We additionally use the [DBA Stack Exchange dataset](https://archive.org/download/stackexchange/dba.stackexchange.com.7z) to evaluate IncAINDD under temporal updates.


 Due to file size limitations, this repository includes only a few example incremental datasets for testing IncAINDD and comparing its performance with the batch approach. Additional datasets can be prepared in the same format. We also provide a script for generating incremental datasets in the `Data_generation` folder.

The following four archives are provided, all with a 30% update ratio:

- `CENSUS`: insertion-only, deletion-only, and mixed update scenarios.
- `WIKI_Ins`: insertion-only updates.
- `WIKI_Del`: deletion-only updates.
- `WIKI_Mix`: mixed updates.

## Data Generation Script Usage

The script requires Python 3 and uses only the Python standard library. Run the following commands from the `Data_generation` folder. Place `CENSUS.csv` in the same folder as the script, or replace it with the path to your input CSV file.

```bash
# Insertion-only updates with a 30% update ratio
python generate_incremental_datasets.py CENSUS.csv --ratio 30 --mode insert --output CENSUS_insert30

# Deletion-only updates with a 30% update ratio
python generate_incremental_datasets.py CENSUS.csv --ratio 30 --mode delete --output CENSUS_delete30

# Mixed updates: 15% insertions and 15% deletions
python generate_incremental_datasets.py CENSUS.csv --ratio 30 --mode mixed --output CENSUS_mixed30
```

The update ratio is expressed as a percentage of the generated base dataset (`origin`). In mixed mode, insertions and deletions have equal sizes, each accounting for half of the total update ratio. Row counts are rounded down, so the actual ratio may be slightly smaller than requested.

A `summary.json` file records the row counts, actual update ratios, and generation parameters.

Use the optional `--seed` argument for reproducible splits:

```bash
python generate_incremental_datasets.py CENSUS.csv --ratio 30 --mode mixed --output CENSUS_mixed30 --seed 42
```

If `--seed` is omitted, the split is randomized on each run.

By default, the script expects a comma-separated CSV with a header and UTF-8 encoding. Use `--no-header` for files without a header, `--delimiter` to specify another separator, or `--encoding` to change the encoding.

The output directory must not already exist.

# Experimental Results on AIND Discovery Effectiveness
The datasets and experimental results for Exp17–19 in Section 7.4,“Effectiveness of AIND Discovery,” are provided below:

- `Exp-17`: The `Del_results` and `Ins_results` folders contain the discovered AINDs for eight datasets under deletion and insertion semantics, respectively.
- `Exp-18`: This folder contains the meaningful INDs identified in GENOME and the AINDs discovered under both semantics at different thresholds.
- `Exp-19`: This folder contains the CENSUS datasets with injected errors used to evaluate AIND discovery under different error types. The three exact INDs used before error injection are:
  - `CENSUS.csv - column3 ⊆ CENSUS.csv - column1`
  - `CENSUS.csv - column4 ⊆ CENSUS.csv - column1`
  - `CENSUS.csv - column4 ⊆ CENSUS.csv - column3`