import torch, torchvision, litert_torch, sys
class Embed(torch.nn.Module):
    def __init__(s):
        super().__init__()
        m = torchvision.models.mobilenet_v3_small(weights=torchvision.models.MobileNet_V3_Small_Weights.IMAGENET1K_V1).eval()
        s.features, s.pool = m.features, m.avgpool
        s.register_buffer("mean", torch.tensor([0.485,0.456,0.406]).view(1,3,1,1))
        s.register_buffer("std", torch.tensor([0.229,0.224,0.225]).view(1,3,1,1))
    def forward(s, x):            # x: [1,3,160,160] RGB 0..1
        f = s.pool(s.features((x - s.mean) / s.std)).flatten(1)
        return f / (f.norm(dim=1, keepdim=True) + 1e-6)
m = Embed().eval()
torch.save(m.state_dict(), "embed_state.pt")
x = torch.rand(1,3,160,160)
e = litert_torch.convert(m, (x,))
e.export("look_embedder_fp32.tflite")
try:
    from litert_torch.generative.quantize import quant_recipes
except Exception: quant_recipes=None
print("ok")
