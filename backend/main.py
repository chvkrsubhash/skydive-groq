import json
import os
from typing import Any, Dict, List, Optional

from dotenv import load_dotenv
from fastapi import FastAPI, File, HTTPException, UploadFile
from groq import Groq
from pydantic import BaseModel, Field

load_dotenv()

app = FastAPI(title="Skydive Groq Backend", version="1.0.0")

VISION_MODEL = "qwen/qwen3.8-27b"
TEXT_MODEL = "openai/gpt-oss-20b"
WHISPER_MODEL = "whisper-large-v3-turbo"

SYSTEM_PROMPT = """You are Skydive Groq, an autonomous Android screen-control agent.
You receive:
- goal: the user's objective.
- ui_tree: a list of visible interactive/labeled UI elements on the Android screen, each with node_id, text, content_desc, class, clickable, editable, and bounds.
- history: a list of previous actions already taken.
- (optional) screenshot: the current screen image.

Return strictly ONE valid JSON object representing the single next action, choosing ONLY from these exact schemas:
1. {"action": "tap", "node_id": <int>, "reason": "<short>"}
2. {"action": "type", "node_id": <int>, "text": "<string>", "reason": "<short>"}
3. {"action": "scroll", "direction": "down"|"up", "reason": "<short>"}
4. {"action": "back", "reason": "<short>"}
5. {"action": "home", "reason": "<short>"}
6. {"action": "done", "message": "<summary>"}

Rules:
- Only use node_id values that exist in ui_tree.
- Output strictly a single JSON object with no markdown fences, no commentary, and no extra keys.
- Avoid repeating the exact same failed action from history; try scrolling, going back, or an alternative element.
- If the goal is fully achieved, return {"action": "done", "message": "<concise summary>"}.
- SAFETY RULE: If a UPI PIN, OTP, banking login, password field, or final payment button is visible, immediately return {"action": "done", "message": "Stopped on a sensitive screen. Please complete it manually."}."""


class ActRequest(BaseModel):
    goal: str = Field(..., min_length=1)
    ui_tree: List[Dict[str, Any]] = Field(default_factory=list)
    history: List[str] = Field(default_factory=list)
    screenshot_base64: Optional[str] = None


def get_groq_client() -> Groq:
    api_key = os.getenv("GROQ_API_KEY", "").strip()
    if not api_key:
        raise HTTPException(
            status_code=500,
            detail="GROQ_API_KEY is not configured in backend/.env",
        )
    return Groq(api_key=api_key)


def _normalize_data_url(screenshot_base64: str) -> str:
    raw = screenshot_base64.strip()
    if raw.startswith("data:image/"):
        return raw
    return f"data:image/jpeg;base64,{raw}"


def _parse_action_json(content: str) -> Dict[str, Any]:
    text = (content or "").strip()
    if not text:
        raise HTTPException(status_code=502, detail="Empty response from Groq model")
    try:
        parsed = json.loads(text)
    except json.JSONDecodeError as exc:
        raise HTTPException(
            status_code=502,
            detail=f"Model returned invalid JSON: {exc.msg}",
        ) from exc

    if not isinstance(parsed, dict) or "action" not in parsed:
        raise HTTPException(
            status_code=502,
            detail="Model JSON missing required 'action' field",
        )

    allowed_actions = {"tap", "type", "scroll", "back", "home", "done"}
    action = str(parsed.get("action", "")).strip()
    if action not in allowed_actions:
        raise HTTPException(
            status_code=502,
            detail=f"Unsupported action returned by model: {action}",
        )
    parsed["action"] = action
    return parsed


@app.get("/health")
def health() -> Dict[str, str]:
    return {"status": "ok"}


@app.post("/transcribe")
async def transcribe(file: UploadFile = File(...)) -> Dict[str, str]:
    client = get_groq_client()
    audio_bytes = await file.read()
    if not audio_bytes:
        raise HTTPException(status_code=400, detail="Uploaded audio file is empty")

    filename = file.filename or "audio.m4a"
    try:
        transcription = client.audio.transcriptions.create(
            file=(filename, audio_bytes),
            model=WHISPER_MODEL,
            response_format="json",
            temperature=0,
        )
    except Exception as exc:
        raise HTTPException(
            status_code=502,
            detail=f"Groq transcription failed: {exc}",
        ) from exc

    text = getattr(transcription, "text", None)
    if text is None and isinstance(transcription, dict):
        text = transcription.get("text", "")
    return {"text": (text or "").strip()}


@app.post("/act")
def act(payload: ActRequest) -> Dict[str, Any]:
    client = get_groq_client()

    user_context = {
        "goal": payload.goal,
        "history": payload.history,
        "ui_tree": payload.ui_tree,
    }
    context_text = json.dumps(user_context, ensure_ascii=False)

    has_screenshot = bool(payload.screenshot_base64 and payload.screenshot_base64.strip())
    if has_screenshot:
        model = VISION_MODEL
        messages = [
            {"role": "system", "content": SYSTEM_PROMPT},
            {
                "role": "user",
                "content": [
                    {
                        "type": "text",
                        "text": f"Analyze the screenshot and UI tree, then return the single next JSON action.\n{context_text}",
                    },
                    {
                        "type": "image_url",
                        "image_url": {
                            "url": _normalize_data_url(payload.screenshot_base64 or ""),
                        },
                    },
                ],
            },
        ]
    else:
        model = TEXT_MODEL
        messages = [
            {"role": "system", "content": SYSTEM_PROMPT},
            {
                "role": "user",
                "content": f"Choose the single next JSON action for this screen state.\n{context_text}",
            },
        ]

    try:
        completion = client.chat.completions.create(
            model=model,
            messages=messages,
            response_format={"type": "json_object"},
            temperature=0.0,
        )
    except Exception as exc:
        raise HTTPException(
            status_code=502,
            detail=f"Groq inference failed ({model}): {exc}",
        ) from exc

    content = completion.choices[0].message.content if completion.choices else ""
    return _parse_action_json(content or "")


if __name__ == "__main__":
    import uvicorn

    uvicorn.run("main:app", host="0.0.0.0", port=8000, reload=True)

