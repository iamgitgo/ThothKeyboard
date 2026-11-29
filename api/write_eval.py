"""Thoth E quality check: made-up samples through the real prompts + live LM Studio, printed for a human/agent to judge.
Run: python3 write_eval.py [mode ...] > write_eval_out.txt     (no real chats; every sample is invented)"""
import os, sys, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import keyboard_api as k

SAMPLES = {
    "translate_zh": [
        "Hi Lily, thanks for the quote. Can you send 3 samples of the 50ml MON FRAGRANCE bottle in frosted glass? We need pricing for 5000 pcs.",
        "The caps arrived with scratches. Please send photos of the next batch before shipping and confirm the lead time is still 25 days.",
        "We can pay 30% deposit now and the rest after we approve the sample. Is that OK? Please send the invoice in USD.",
        "Please change the box size to 12 x 6 x 6 cm and keep the gold foil logo exactly as in the attached artwork.",
    ],
    "translate_zh_en": [
        "你好，50ml玻璃瓶的MOQ是3000个，交货期25天，价格是每个1.2美元，FOB深圳。",
        "我们已经收到你的订单。样品下周三寄出，请提供收货地址和电话。",
        "抱歉，这批瓶盖有划痕，我们会重新生产，大概需要7天。",
    ],
    "pinyin": ["你好，谢谢你的报价。", "样品下周三寄出，请提供收货地址。"],
    "summarize": [
        "Hi team, the new shipment of 2000 bottles arrives on Tuesday. Please check the labels before packing, and tell me if anything is damaged. Also the supplier wants a deposit of 30 percent by Friday, so I need approval from Amit today.",
        "Bhai kal ka plan yeh hai ki subah 10 baje warehouse jaana hai, wahan se 300 boxes uthane hain, fir 2 baje courier wale ko dene hain. Agar kuch miss hua toh mujhe call karna.",
    ],
    "explain": [
        "The MOQ is 3000 pcs and the lead time is 25 days after artwork approval, FOB Shenzhen.",
        "Please remit the balance via wire transfer prior to dispatch, net of any applicable chargebacks.",
    ],
    "ask": ["What does FOB mean in shipping?", "Is 5000 pcs at $1.20 each more than $5,000? Just answer.", "Give me 3 name ideas for a rose and oud perfume."],
    "reply_same": [
        "Hola, ¿cuándo llega mi pedido? Lo necesito para el jueves.",
        "Hi, can you send me the invoice for order 1042 and tell me the shipping cost?",
        "Bhai, order kab tak aa jayega? Mujhe jaldi chahiye.",
        "你好，请问你们可以做3000个金色瓶盖吗？",
    ],
    "email": [
        "- need 3000 caps gold\n- sample first\n- ship by end of month\n- ask for best price",
        "tell Maria the shoot moved to friday 4pm, bring the 3 bottles, no phone calls please",
    ],
    "continue": [
        "Thanks for waiting. We checked the order and",
        "Our new rose and oud perfume is built around one idea:",
        "Bhai kal meeting hai toh main",
    ],
    "tone_1": ["hey can u send the invoice asap thx", "yo the bottles r late again, what's going on"],
    "tone_3": ["hey can u send the invoice asap thx"],
    "tone_5": ["Dear Sir, I would be grateful if you could kindly confirm receipt of this message.", "We regret to inform you that the shipment will be delayed by two days."],
    "dictate_clean": [
        "um so i wanted to uh tell you that the order is is ready you know and haan kal bhej dunga",
        "hello maria this is amit uh like we need three thousand caps by friday okay thanks bye",
        "matlab kal tak mm sample bhej dena aur uh price bhi batana",
    ],
}


def main():
    only = sys.argv[1:] or list(SAMPLES)
    for mode in only:
        print(f"\n===== {mode} =====")
        for i, s in enumerate(SAMPLES[mode], 1):
            t0 = time.time()
            try:
                out = k.rewrite(s, mode)
            except Exception as e:
                out = f"<ERROR {type(e).__name__}>"
            print(f"\n[{i}] IN : {s}\n    OUT: {out}\n    ({int((time.time()-t0)*1000)} ms)")
            if mode == "translate_zh":
                print(f"    BACK: {k.rewrite(out, 'translate_zh_en')}")
                print(f"    PINYIN: {k.rewrite(out, 'pinyin')}")


if __name__ == "__main__":
    main()
