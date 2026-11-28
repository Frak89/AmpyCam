#include <jni.h>
#include <vulkan/vulkan.h>
#include <vector>
#include <cstdint>
#include <cstring>
#include <stdexcept>
static void check(VkResult r){if(r!=VK_SUCCESS)throw std::runtime_error("Vulkan");}
struct Buffer{VkBuffer b=VK_NULL_HANDLE;VkDeviceMemory m=VK_NULL_HANDLE;};
struct Job{
 VkInstance instance=VK_NULL_HANDLE;VkDevice dev=VK_NULL_HANDLE;VkPhysicalDevice phys=VK_NULL_HANDLE;VkQueue queue=VK_NULL_HANDLE;uint32_t family=0;
 Buffer in,out;VkShaderModule shader=VK_NULL_HANDLE;VkDescriptorSetLayout desc=VK_NULL_HANDLE;VkPipelineLayout layout=VK_NULL_HANDLE;VkPipeline pipe=VK_NULL_HANDLE;VkDescriptorPool pool=VK_NULL_HANDLE;VkCommandPool cmdpool=VK_NULL_HANDLE;VkFence fence=VK_NULL_HANDLE;
 ~Job(){if(dev){vkDeviceWaitIdle(dev);if(fence)vkDestroyFence(dev,fence,nullptr);if(cmdpool)vkDestroyCommandPool(dev,cmdpool,nullptr);if(pool)vkDestroyDescriptorPool(dev,pool,nullptr);if(pipe)vkDestroyPipeline(dev,pipe,nullptr);if(layout)vkDestroyPipelineLayout(dev,layout,nullptr);if(desc)vkDestroyDescriptorSetLayout(dev,desc,nullptr);if(shader)vkDestroyShaderModule(dev,shader,nullptr);for(Buffer* b:{&in,&out}){if(b->b)vkDestroyBuffer(dev,b->b,nullptr);if(b->m)vkFreeMemory(dev,b->m,nullptr);}vkDestroyDevice(dev,nullptr);}if(instance)vkDestroyInstance(instance,nullptr);}
 void init(){
  VkApplicationInfo ai{VK_STRUCTURE_TYPE_APPLICATION_INFO};ai.apiVersion=VK_API_VERSION_1_0;
  VkInstanceCreateInfo ci{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};ci.pApplicationInfo=&ai;check(vkCreateInstance(&ci,nullptr,&instance));
  uint32_t n=0;check(vkEnumeratePhysicalDevices(instance,&n,nullptr));std::vector<VkPhysicalDevice> devices(n);check(vkEnumeratePhysicalDevices(instance,&n,devices.data()));
  for(auto d:devices){uint32_t count=0;vkGetPhysicalDeviceQueueFamilyProperties(d,&count,nullptr);std::vector<VkQueueFamilyProperties> q(count);vkGetPhysicalDeviceQueueFamilyProperties(d,&count,q.data());for(uint32_t i=0;i<count;i++)if(q[i].queueFlags&VK_QUEUE_COMPUTE_BIT){phys=d;family=i;break;}if(phys)break;}if(!phys)throw std::runtime_error("No compute");
  float priority=1;VkDeviceQueueCreateInfo qi{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};qi.queueFamilyIndex=family;qi.queueCount=1;qi.pQueuePriorities=&priority;VkDeviceCreateInfo di{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};di.queueCreateInfoCount=1;di.pQueueCreateInfos=&qi;check(vkCreateDevice(phys,&di,nullptr,&dev));vkGetDeviceQueue(dev,family,0,&queue);
 }
 void buffer(Buffer& b,VkDeviceSize size){
  VkBufferCreateInfo bi{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};bi.size=size;bi.usage=VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;bi.sharingMode=VK_SHARING_MODE_EXCLUSIVE;check(vkCreateBuffer(dev,&bi,nullptr,&b.b));VkMemoryRequirements mr;vkGetBufferMemoryRequirements(dev,b.b,&mr);
  VkPhysicalDeviceMemoryProperties mp;vkGetPhysicalDeviceMemoryProperties(phys,&mp);uint32_t type=UINT32_MAX;for(uint32_t i=0;i<mp.memoryTypeCount;i++)if((mr.memoryTypeBits&(1u<<i))&&(mp.memoryTypes[i].propertyFlags&(VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT))==(VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)){type=i;break;}if(type==UINT32_MAX)throw std::runtime_error("No coherent RAM");
  VkMemoryAllocateInfo ma{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};ma.allocationSize=mr.size;ma.memoryTypeIndex=type;check(vkAllocateMemory(dev,&ma,nullptr,&b.m));check(vkBindBufferMemory(dev,b.b,b.m,0));
 }
};
extern "C" JNIEXPORT jintArray JNICALL Java_it_ampy_ampycam_VulkanDetail_dispatch(JNIEnv* e,jclass,jintArray input,jint w,jint h,jint ow,jint oh,jbyteArray spirv){
 try{
 if(w<=0||h<=0||ow<=0||oh<=0||int64_t(w)*h>16000000||int64_t(ow)*oh>16000000||e->GetArrayLength(input)!=w*h)return nullptr;
 jsize len=e->GetArrayLength(spirv);if(len<20||len%4)return nullptr;std::vector<uint32_t> code(len/4);e->GetByteArrayRegion(spirv,0,len,reinterpret_cast<jbyte*>(code.data()));
 Job j;j.init();VkDeviceSize is=VkDeviceSize(w)*h*4,os=VkDeviceSize(ow)*oh*4;j.buffer(j.in,is);j.buffer(j.out,os);
 void* data;check(vkMapMemory(j.dev,j.in.m,0,is,0,&data));e->GetIntArrayRegion(input,0,w*h,reinterpret_cast<jint*>(data));vkUnmapMemory(j.dev,j.in.m);if(e->ExceptionCheck())return nullptr;
 VkShaderModuleCreateInfo si{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};si.codeSize=len;si.pCode=code.data();check(vkCreateShaderModule(j.dev,&si,nullptr,&j.shader));
 VkDescriptorSetLayoutBinding bindings[2]{};for(int i=0;i<2;i++){bindings[i].binding=i;bindings[i].descriptorType=VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;bindings[i].descriptorCount=1;bindings[i].stageFlags=VK_SHADER_STAGE_COMPUTE_BIT;}
 VkDescriptorSetLayoutCreateInfo dl{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};dl.bindingCount=2;dl.pBindings=bindings;check(vkCreateDescriptorSetLayout(j.dev,&dl,nullptr,&j.desc));
 VkPushConstantRange range{VK_SHADER_STAGE_COMPUTE_BIT,0,16};VkPipelineLayoutCreateInfo pl{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};pl.setLayoutCount=1;pl.pSetLayouts=&j.desc;pl.pushConstantRangeCount=1;pl.pPushConstantRanges=&range;check(vkCreatePipelineLayout(j.dev,&pl,nullptr,&j.layout));
 VkComputePipelineCreateInfo pc{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};pc.layout=j.layout;pc.stage.sType=VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;pc.stage.stage=VK_SHADER_STAGE_COMPUTE_BIT;pc.stage.module=j.shader;pc.stage.pName="main";check(vkCreateComputePipelines(j.dev,VK_NULL_HANDLE,1,&pc,nullptr,&j.pipe));
 VkDescriptorPoolSize ps{VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,2};VkDescriptorPoolCreateInfo dp{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};dp.maxSets=1;dp.poolSizeCount=1;dp.pPoolSizes=&ps;check(vkCreateDescriptorPool(j.dev,&dp,nullptr,&j.pool));
 VkDescriptorSetAllocateInfo da{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};da.descriptorPool=j.pool;da.descriptorSetCount=1;da.pSetLayouts=&j.desc;VkDescriptorSet set;check(vkAllocateDescriptorSets(j.dev,&da,&set));
 VkDescriptorBufferInfo buffers[2]={{j.in.b,0,is},{j.out.b,0,os}};VkWriteDescriptorSet writes[2]{};for(int i=0;i<2;i++){writes[i].sType=VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;writes[i].dstSet=set;writes[i].dstBinding=i;writes[i].descriptorCount=1;writes[i].descriptorType=VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;writes[i].pBufferInfo=&buffers[i];}vkUpdateDescriptorSets(j.dev,2,writes,0,nullptr);
 VkCommandPoolCreateInfo cp{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};cp.queueFamilyIndex=j.family;check(vkCreateCommandPool(j.dev,&cp,nullptr,&j.cmdpool));
 VkCommandBufferAllocateInfo ca{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};ca.commandPool=j.cmdpool;ca.level=VK_COMMAND_BUFFER_LEVEL_PRIMARY;ca.commandBufferCount=1;VkCommandBuffer cmd;check(vkAllocateCommandBuffers(j.dev,&ca,&cmd));VkCommandBufferBeginInfo cb{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};check(vkBeginCommandBuffer(cmd,&cb));
 vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,j.pipe);vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,j.layout,0,1,&set,0,nullptr);int params[4]={w,h,ow,oh};vkCmdPushConstants(cmd,j.layout,VK_SHADER_STAGE_COMPUTE_BIT,0,16,params);vkCmdDispatch(cmd,(ow+15)/16,(oh+15)/16,1);
 VkMemoryBarrier mb{VK_STRUCTURE_TYPE_MEMORY_BARRIER};mb.srcAccessMask=VK_ACCESS_SHADER_WRITE_BIT;mb.dstAccessMask=VK_ACCESS_HOST_READ_BIT;vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,VK_PIPELINE_STAGE_HOST_BIT,0,1,&mb,0,nullptr,0,nullptr);check(vkEndCommandBuffer(cmd));
 VkFenceCreateInfo fi{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};check(vkCreateFence(j.dev,&fi,nullptr,&j.fence));VkSubmitInfo sub{VK_STRUCTURE_TYPE_SUBMIT_INFO};sub.commandBufferCount=1;sub.pCommandBuffers=&cmd;check(vkQueueSubmit(j.queue,1,&sub,j.fence));check(vkWaitForFences(j.dev,1,&j.fence,VK_TRUE,UINT64_MAX));
 jintArray result=e->NewIntArray(ow*oh);if(!result)return nullptr;check(vkMapMemory(j.dev,j.out.m,0,os,0,&data));e->SetIntArrayRegion(result,0,ow*oh,reinterpret_cast<jint*>(data));vkUnmapMemory(j.dev,j.out.m);return result;
 }catch(...){return nullptr;}
}
