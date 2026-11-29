"""
Train a KNeighborsRegressor on the cleaned daft_housing_data dataset.

The KNN regressor is wrapped in TransformedTargetRegressor so that:
  - during fit  → y is transformed with log1p
  - during predict → the model's output is transformed back with expm1

Result: pipeline.predict(X) returns prices in EUR, which is exactly
what the FastAPI layer (app/main.py) expects.

Run:    python -m ml.train_daft_housing_model_knn
Reads:  ml/data/clean/daft_housing_data_clean.csv
Writes: ml/model/daft_housing_model_knn.joblib
"""

import numpy as np
import pandas as pd
import joblib

from sklearn.model_selection import train_test_split
from sklearn.compose import ColumnTransformer, TransformedTargetRegressor
from sklearn.pipeline import Pipeline
from sklearn.preprocessing import OneHotEncoder, StandardScaler
from sklearn.impute import SimpleImputer
from sklearn.neighbors import KNeighborsRegressor
from sklearn.metrics import mean_absolute_error, r2_score, mean_squared_error

from config import CLEAN_DATA_PATH, MODEL_DIR, KNN_MODEL_PATH
from ml.clean_daft_housing_data import build_clean_dataset


# ==========================================
# 1. LOAD DATASET
# ==========================================

if not CLEAN_DATA_PATH.exists():
    print("Cleaned dataset not found — building it now.")
    df = build_clean_dataset()
else:
    print(f"Loading cleaned dataset: {CLEAN_DATA_PATH}")
    df = pd.read_csv(CLEAN_DATA_PATH)

print("Dataset loaded.")
print("Rows:", len(df))
print("Columns:", list(df.columns))


# ==========================================
# 2. FEATURES & TARGET
# ==========================================

features = [
    "bedrooms",
    "bathrooms",
    "floor_area",
    "property_type",
    "ber_rating",
    "county",
    "year_built",
]
target = "price"

X = df[features]
y = df[target]        # raw euros — the log transform lives inside the pipeline


# ==========================================
# 3. SPLIT
# ==========================================

X_train, X_test, y_train, y_test = train_test_split(
    X, y, test_size=0.2, random_state=42,
)


# ==========================================
# 4. FEATURE TYPES
# ==========================================

numeric_features     = ["bedrooms", "bathrooms", "floor_area", "year_built"]
categorical_features = ["property_type", "ber_rating", "county"]


# ==========================================
# 5. PREPROCESSING  (scaling critical for KNN)
# ==========================================

numeric_pipeline = Pipeline([
    ("imputer", SimpleImputer(strategy="median")),
    ("scaler",  StandardScaler()),
])

categorical_pipeline = Pipeline([
    ("imputer", SimpleImputer(strategy="most_frequent")),
    ("onehot",  OneHotEncoder(handle_unknown="ignore")),
])

preprocessor = ColumnTransformer([
    ("numeric",     numeric_pipeline,     numeric_features),
    ("categorical", categorical_pipeline, categorical_features),
])


# ==========================================
# 6. MODEL (wrapped so log/expm1 are automatic)
# ==========================================

base_knn = KNeighborsRegressor(
    n_neighbors=7,
    weights="distance",
    metric="minkowski",
    p=2,
    n_jobs=-1,
)

model = TransformedTargetRegressor(
    regressor=base_knn,
    func=np.log1p,          # applied to y during fit
    inverse_func=np.expm1,  # applied to predictions during predict
)


# ==========================================
# 7. PIPELINE
# ==========================================

pipeline = Pipeline([
    ("preprocessor", preprocessor),
    ("model",        model),
])


# ==========================================
# 8. TRAIN
# ==========================================

print("\nTraining KNeighborsRegressor (log-target, auto-inverse)…")
pipeline.fit(X_train, y_train)
print("Training complete.")


# ==========================================
# 9. EVALUATE  — predictions are already euros
# ==========================================

preds  = pipeline.predict(X_test)      # ✅ euros — no manual expm1 needed
actual = y_test                        # ✅ euros

mae = mean_absolute_error(actual, preds)
r2  = r2_score(actual, preds)
rmse = np.sqrt(mean_squared_error(actual, preds))
mape = np.mean(np.abs((actual - preds) / actual)) * 100
median_price = actual.median()

print("\nModel evaluation")
print("----------------")
print(f"Mean Absolute Error : €{mae:,.2f}")
print(f"R² Score            : {r2:,.4f}")
print(f"RMSE                : €{rmse:,.0f}")
print(f"MAPE                : {mape:.2f}%")
print(f"MAE as % of median  : {mae/median_price*100:.2f}%")
print(f"Median actual price : €{median_price:,.0f}")

# --- Cross-validation (honest performance estimate) ---
from sklearn.model_selection import cross_val_score
cv_scores = cross_val_score(pipeline, X, y, cv=5, scoring="r2")
print(f"\nCV R² scores        : {', '.join(f'{s:.4f}' for s in cv_scores)}")
print(f"CV R² mean          : {cv_scores.mean():.4f} ± {cv_scores.std():.4f}")

# --- Overfitting check ---
train_pred = pipeline.predict(X_train)
train_r2 = r2_score(y_train, train_pred)
print(f"\nTrain R²            : {train_r2:.4f}")
print(f"Test  R²            : {r2:.4f}")
print(f"Overfit gap         : {train_r2 - r2:.4f}")

# --- Baseline comparison ---
from sklearn.dummy import DummyRegressor
baseline = DummyRegressor(strategy="median").fit(X_train, y_train)
base_pred = baseline.predict(X_test)
print(f"\nBaseline MAE        : €{mean_absolute_error(y_test, base_pred):,.0f}")
print(f"Baseline R²         : {r2_score(y_test, base_pred):.4f}")

# --- Feature importance (KNN has none; report transformed feature count instead) ---
feat_names = pipeline.named_steps["preprocessor"].get_feature_names_out()
print(f"\nTransformed feature count: {len(feat_names)}")
print("Note: KNeighborsRegressor has no feature_importances_ attribute "
      "(distance-based, not tree-based).")

print("\nSample predictions")
print("------------------")
for a, p in zip(actual.iloc[:10], preds[:10]):
    print(
        f"Actual: €{a:,.0f} | "
        f"Predicted: €{p:,.0f} | "
        f"Difference: €{abs(a - p):,.0f}"
    )

# ==========================================
# 10. SANITY CHECK — predict on a single request
# ==========================================

sample = pd.DataFrame([{
    "bedrooms": 3,
    "bathrooms": 2,
    "floor_area": 110.5,
    "property_type": "House",
    "ber_rating": "B2",
    "county": "Dublin",
    "year_built": 2005,
}])

print("\nSanity check (single-row prediction):")
print(f"  € {pipeline.predict(sample)[0]:,.2f}   (should be a realistic euro price)")


# ==========================================
# 11. SAVE
# ==========================================

MODEL_DIR.mkdir(parents=True, exist_ok=True)
joblib.dump(pipeline, KNN_MODEL_PATH)

print("\nModel saved as:")
print(KNN_MODEL_PATH)