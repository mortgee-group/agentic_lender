# Prequisites
## Ollama
You will need to have Ollama installed on your machine because one of the project requirements is to have at least one local LLM.
- `https://ollama.com/download`

Once installed run these command in terminal
- `ollama`
- `ollama pull llama3.2`

## API keys

The current default underwriting pipeline uses Groq for cloud LLM tasks and
Ollama locally. OpenRouter is an optional second cloud provider for the
valuation task on this test branch. OpenAI and Gemini keys are not required
for the current default or OpenRouter experiment.

### Get a Groq API key

1. Visit https://console.groq.com/keys and sign in or create an account.
2. Create an API key, give it a descriptive name (e.g. AgenticLender), and
   copy it securely.
3. Add it to the private ALAI/.env file as GROQ_API_KEY.

### Get an OpenRouter API key (free model)

1. Visit https://openrouter.ai/ and create a free account or sign in.
2. Open https://openrouter.ai/settings/keys.
3. Select Create API Key, give it a descriptive name (e.g. AgenticLender),
   and create the key. Copy the full key and keep it private.
4. No card or credit purchase is needed to use designated free model variants.
   Do not add a payment method or enable automatic credit top-ups for this test.
   Free variants are rate-limited (currently 20 requests/minute and 50/day
   for accounts without purchases); requests may fail when the limit is reached.
   Check https://openrouter.ai/collections/free-models for current availability.
5. In the repository's ALAI directory, create or edit the file named .env
   (not ALWeb/.env.local, not .venv/.env, and not .env.txt).

On Windows PowerShell, from the repository root:

```powershell
cd ALAI
notepad .env
```

For the OpenRouter underwriting experiment, use the following entries:

```dotenv
GROQ_API_KEY=your_private_groq_key
OPENROUTER_API_KEY=your_private_openrouter_key
OPENROUTER_MODEL=nvidia/nemotron-3.5-lightning:free
VALUATION_LLM_PROVIDER=openrouter
```

Replace the placeholders with your own keys. If only running the standalone
OpenRouter smoke test, the Groq key is not needed. Keep the keys private;
ALAI/.env is gitignored. Never commit credentials, place them in frontend
configuration, or share them in screenshots or messages. If a key has been
exposed, revoke it on the provider's API keys page and create a replacement.

For the legacy optional Gemini/OpenAI configurations, keys can be created at
https://aistudio.google.com/api-keys and https://platform.openai.com/api-keys.

## OpenRouter valuation experiment (synthetic data only)

The default is still Groq. This branch can test a second cloud model without
changing the existing deterministic Random Forest, /ai/assess, or prediction endpoints.
Follow the API key instructions above, then ensure the private ALAI/.env file
contains the following OpenRouter settings:

```dotenv
OPENROUTER_API_KEY=your_private_key
OPENROUTER_MODEL=nvidia/nemotron-3.5-lightning:free
VALUATION_LLM_PROVIDER=openrouter
```

After installing requirements, run from ALAI:

```powershell
python -m openrouter_valuation
python -m unittest discover -s tests -p test_openrouter_valuation.py
```

The first command sends one synthetic collateral prompt and prints the actual
model, tokens, cost (if reported), and validated valuation JSON. It does not
need Groq, Ollama or the trained model. The second runs offline mocked tests.
For a full synthetic underwriting assessment, start ALAI with the .env file
and POST to /api/v1/ai/underwrite.

```powershell
uvicorn app.main:app --env-file .env --host 0.0.0.0 --port 8000
```

The selected valuation task sends only the numeric RF
figures, asking price and requested loan (no previous agent context or raw
borrower details). Other agents and RF verification remain unchanged.
The server log records the OpenRouter model and usage. Output is capped at
512 completion tokens (including any reasoning); the request asks OpenRouter to
turn reasoning off. If the provider ignores that setting and exhausts the budget,
the test reports the token-limit failure explicitly. JSON is validated locally
because the selected endpoint does not enforce structured output.
On quota exhaustion (429), missing credentials, invalid output or timeout,
the experiment fails explicitly rather than hiding an unsuccessful test behind
Groq fallback. Set VALUATION_LLM_PROVIDER=groq (or remove it) and restart to
restore the original behavior. Free model availability and quotas can change.
Use synthetic data only; the NVIDIA free endpoint prohibits personal or
confidential information. No API key or billing details belong in git.

# How to run
## Create venv using python 3.12
`py -3.12 -m venv .venv`
## Activate venv
`.\.venv\Scripts\Activate`
## Install requirements
`pip install -r requirements.txt`
## Run clean_daft_housing_data
 `python -m ml.clean_daft_housing_data`
## Run train_daft_housing_model_knn 
`python -m ml.train_daft_housing_model_knn`
## Run train_daft_housing_model_rf
`python -m ml.train_daft_housing_model_rf`
## Start api
`uvicorn app.main:app --reload --host 0.0.0.0 --port 8000`

## Aditional notes
Before starting, ensure both models: random forrest and k nerarest neighbour exist in ml/model folder.
If running any other service localy that use port 8000, when starting uvicorn command just use port 5000 or any other.
`uvicorn app.main:app --reload --host 0.0.0.0 --port 5000`

# Endpoints
Once service is running you can find documentation about available 
endpoints via `http://localhost:8000/docs`

## GET  /api/v1/health
### Response
```json
{
    "ollama_reachable": true,
    "gemini_key_set": true,
    "groq_key_set": true
}
``` 
## AL-Mobile (Fair-Price Property Checker), AL-Web (Collateral Assessment View)
## POST /api/v1/ml/predict/knn
### Request Body
```json
{
  "bedrooms": 3,
  "bathrooms": 2,
  "floor_area": 110,
  "property_type": "Detached",
  "ber_rating": "B2",
  "county": "Dublin",
  "year_built": 2005
}
```
### Response
```json
{
    "model": "knn",
    "prediction": 665584.83}
```
## AL-Mobile (Fair-Price Property Checker), AL-Web (Collateral Assessment View)
## POST /api/v1/ml/predict/rf			
### Request Body
```json
{
  "bedrooms": 3,
  "bathrooms": 2,
  "floor_area": 110,
  "property_type": "Detached",
  "ber_rating": "B2",
  "county": "Dublin",
  "year_built": 2005
}
```
### Response
```json
{
    "model": "rf",
    "prediction": 509479.25
}
```
## AI audit &deliberation .Underwrite agent
## POST /api/v1/ai/underwrite 		
### Request Body
```json
{
  "applicationId": "APP-001",
  "borrowerId": "firebase_uid_123",
  "brokerId": "firebase_uid_456",
  "householdAnnualGrossIncome": 75000,
  "existingDebtLiabilities": 10000,
  "deposit": 70000,
  "requestedMortgageTerm": 30,
  "sellerAskingPrice": 350000,
  "requestedLoanAmount": 280000,
  "property": {
    "county": "Kilkenny",
    "floor_area": 115,
    "bedrooms": 3,
    "bathrooms": 2,
    "year_built": 2005,
    "property_type": "SEMI_DETACHED",
    "ber_rating": "B2"
  }
}
```
### Response
```json
{
    "applicationId": "APP-001",
    "borrowerId": "firebase_uid_123",
    "brokerId": "firebase_uid_456",
    "decision": "DECLINE",
    "rationale": "The requested mortgage of €280,000 exceeds the regulatory borrowing limit of €262,500 (3.5× annual income). Stress‑tested monthly repayment at 4.65 % is €1,445, leading to a total debt‑service of €2,278 per month and a DTI of 36.5 %, which is within typical lender limits but the loan amount breaches the cap.",
    "ltv": 108.8,
    "dti": 36.5,
    "risk_rating": 4,
    "conditions": [
        "Requested mortgage exceeds regulatory borrowing limit",
        "Stress-tested monthly repayment exceeds typical lender limits"
    ],
    "credit_memo": "Full audit-ready credit memorandum text",
    "agent_trails":"decision='DECLINE' rationale='The requested mortgage of €280,000 exceeds the regulatory borrowing limit of €262,500 (3.5× annual income). Stress‑tested monthly repayment at 4.65\ % is €1,445, leading to a total debt‑service of €2,278 per month and a DTI of 36.5\ %, which is within typical lender limits but the loan amount breaches the cap.' ltv=108.8 dti=36.5 risk_rating=4 conditions=['Requested mortgage exceeds regulatory borrowing limit', 'Stress-tested monthly repayment exceeds typical lender limits'] credit_memo='Full audit-ready credit memorandum text'",
    "agent_outputs": {
        "affordability": {
            "dti": 36.5,
            "stress_tested_repayment": 1445.0,
            "max_borrowing_capacity": 262500.0,
            "affordability_verdict": "Fail",
            "notes": "Requested mortgage of €280,000 exceeds the regulatory borrowing limit of €262,500 (3.5× annual income). Stress‑tested monthly repayment at 4.65 % is €1,445, leading to a total debt‑service of €2,278 per month and a DTI of 36.5 %, which is within typical lender limits but the loan amount breaches the cap. Hence the application is not affordable under the regulatory framework."
        },
        "valuation": {
            "predicted_value": 257529.75,
            "overvaluation_pct": 35.92,
            "ltv": 108.8,
            "collateral_risk": "High",
            "notes": "The asking price of €350,000 is about 35.9% above the ML‑predicted fair value of €257,530, indicating significant overvaluation. The requested loan amount of €280,000 results in an LTV of 108.8% based on the predicted value, far exceeding the 90% threshold and the regulatory borrowing cap of €262,500. Given the high LTV and substantial overvaluation, the collateral risk is classified as High and the loan would not be approved without substantial justification or additional security."
        },
        "market_research": {
            "ecb_rate": 2.65,
            "summary": "Irish mortgage lending operates under the Central Bank of Ireland’s macro‑prudential framework, which caps borrowing at 3.5 times gross household income, limits loan‑to‑value to 90 % for first‑time buyers (subject to an exception allowance), and requires stress‑testing new residential loans at the ECB main refinancing rate plus 2 percentage points (i.e., 4.65 %). The ECB’s current main refinancing rate is 2.65 % (ECB MRR_FR). These parameters define the affordability and eligibility thresholds for mortgage underwriting today."
        }
    },
    "ecb_benchmark_rate": 2.65,
    "ecb_rate_source": "live",
    "stress_test_rate": 4.65,
    "estimatedLTV": 108.8,
    "DTI": 36.5,
    "approvalLikelihood": "Low",
    "riskTier": "Tier 4",
    "lifecycleStatus": "AI_DELIBERATED"
}
```					
## Macro stress testing simulator/agent
## POST /api/v1/ai/stress-test			
### Request Body
```json
{
  "rate_shock_bps": 200,
  "property_drop_pct": 10,
  "applications": [
    {
      "applicationId": "APP-001",
      "householdAnnualGrossIncome": 95000,
      "existingDebtLiabilities": 12000,
      "deposit": 80000,
      "requestedMortgageTerm": 30,
      "sellerAskingPrice": 520000,
      "current_rate_pct": 3.75,
      "property": {
        "county": "Dublin",
        "floor_area": 110,
        "bedrooms": 3,
        "bathrooms": 2,
        "year_built": 2005,
        "property_type": "DETACHED",
        "ber_rating": "B2"
      }
    }
  ]
}
```
### Response
```json
{
    "rate_shock_bps": 200,
    "property_drop_pct": 10.0,
    "summary": {
        "total": 1,
        "become_unaffordable": 0,
        "ltv_breaches_90": 1,
        "ltv_breaches_100": 0
    },
    "results": [
        {
            "applicationId": "APP-001",
            "stressed_repayment": 2567.72,
            "stressed_dti": 45.07,
            "stressed_ltv": 95.96,
            "stressed_risk_rating": 5,
            "original_risk_rating": 3,
            "verdict": "MARGINAL"
        }
    ]
}
 
```
## valuation agent/ loan file & collatoral assesment view
## POST /api/v1/ai/assess				
### Request Body
```json
{
  "householdAnnualGrossIncome": 95000,
  "existingDebtLiabilities": 12000,
  "deposit": 80000,
  "requestedMortgageTerm": 30,
  "sellerAskingPrice": 520000,
  "property": {
    "county": "Dublin",
    "floor_area": 110,
    "bedrooms": 3,
    "bathrooms": 2,
    "year_built": 2005,
    "property_type": "DETACHED",
    "ber_rating": "B2"
  }
}
```
### Response
```json
{
    "predicted_value": 509479.25,
    "overvaluation_pct": 2.07,
    "ltv": 86.36,
    "dti": 41.29,
    "stress_tested_repayment": 2268.8,
    "max_borrowing_capacity": 332500.0,
    "ecb_benchmark_rate": 2.65,
    "ecb_rate_source": "live",
    "stress_test_rate": 4.65
}
```
## Origination pipeline view
## POST /api/v1/ml/predict/rf/batch
### Request Body
```json
{
  "items": [
    {
      "property": {
        "county": "Dublin",
        "floor_area": 110,
        "bedrooms": 3,
        "bathrooms": 2,
        "year_built": 2005,
        "property_type": "DETACHED",
        "ber_rating": "B2"
      },
      "asking_price": 520000,
      "loan_amount": 440000
    },
    {
      "property": {
        "county": "Cork",
        "floor_area": 75,
        "bedrooms": 2,
        "bathrooms": 1,
        "year_built": 2018,
        "property_type": "APARTMENT",
        "ber_rating": "A3"
      },
      "asking_price": 320000,
      "loan_amount": 260000
    }
  ]
}
```
### Response
```json
{
    "results": [
        {
            "prediction": 509479.25,
            "ltv": 86.36,
            "overvaluation_pct": 2.07
        },
        {
            "prediction": 283418.03,
            "ltv": 91.74,
            "overvaluation_pct": 12.91
        }
    ]
}
```

# Testing
To run tests all test\
``` 
cmd

python -m pytest -v

```
- Ensure your API keys are in .env,
- ollama is running
- Both ML models are trained and exist in `ml/model` directory